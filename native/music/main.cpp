#define NOMINMAX
#include <windows.h>
#include <unknwn.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Media.h>
#include <winrt/Windows.Media.Control.h>
#include <winrt/Windows.Data.Json.h>
#include <winrt/Windows.Storage.Streams.h>
#include <winrt/Windows.Graphics.Imaging.h>
#include <winrt/Windows.Security.Cryptography.h>
#include <atomic>
#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <cmath>
#include <limits>
#include <iostream>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

using namespace winrt;
using namespace Windows::Media;
using namespace Windows::Media::Control;
using namespace Windows::Data::Json;
using namespace Windows::Storage::Streams;
using namespace Windows::Graphics::Imaging;
using namespace std::chrono_literals;
static std::mutex outputMutex, dirtyMutex;
static std::condition_variable dirtySignal;
// The condition predicate and every mutation use the same mutex: no lost wake.
static bool stopping=false, watching=false;
static uint64_t dirtySequence=0, dirtyMask=0;
static std::atomic<uint64_t> operationCount{0};
static constexpr size_t MAX_LINE=65536, MAX_SESSIONS=16;
static constexpr size_t MAX_OUTPUT=524288;
static thread_local std::chrono::steady_clock::time_point requestDeadline=std::chrono::steady_clock::time_point::max();
struct Apartment { Apartment(){init_apartment(apartment_type::multi_threaded);} ~Apartment(){uninit_apartment();} };
struct Deadline {
 std::chrono::steady_clock::time_point previous=requestDeadline;
 Deadline(){requestDeadline=std::chrono::steady_clock::now()+4s;}
 ~Deadline(){requestDeadline=previous;}
};
template<class T> struct CloseOnExit { T const& value; ~CloseOnExit(){try{value.Close();}catch(...){}} };
static JsonValue str(hstring const& s){return JsonValue::CreateStringValue(s);}
static JsonValue text(std::string const& s){return str(to_hstring(s));}
static JsonValue number(double n){return JsonValue::CreateNumberValue(n);}
static JsonValue flag(bool v){return JsonValue::CreateBooleanValue(v);}
static JsonValue ticks(int64_t n){return text(std::to_string(n));}
static hstring bounded(hstring const& v,size_t n=1024){
 std::wstring result;result.reserve((std::min<size_t>)(v.size(),n));
 for(size_t i=0;i<v.size()&&result.size()<n;++i){
  auto ch=v[i];
  if(ch>=0xd800&&ch<=0xdbff){
   if(i+1<v.size()&&v[i+1]>=0xdc00&&v[i+1]<=0xdfff){if(result.size()+2>n)break;result.push_back(ch);result.push_back(v[++i]);}
   else result.push_back(0xfffd);
  }else result.push_back(ch>=0xdc00&&ch<=0xdfff?0xfffd:ch);
 }
 return hstring(result);
}
static void send(JsonObject const& obj){
 auto value=to_string(obj.Stringify());
 if(value.size()>MAX_OUTPUT) throw std::runtime_error("OUTPUT_BOUND");
 std::lock_guard<std::mutex> lock(outputMutex);std::cout<<value<<'\n'<<std::flush;if(!std::cout.good())throw std::runtime_error("OUTPUT_CLOSED");
}
static void dirty(uint64_t mask){{std::lock_guard<std::mutex> lock(dirtyMutex);if(stopping)return;dirtyMask|=mask;++dirtySequence;}dirtySignal.notify_one();}
static void stopEvents(){{std::lock_guard<std::mutex> lock(dirtyMutex);stopping=true;}dirtySignal.notify_all();}
static void setWatching(bool enabled){{std::lock_guard<std::mutex> lock(dirtyMutex);watching=enabled;if(!enabled)dirtyMask=0;}dirtySignal.notify_all();}
template<class T> static auto awaitResult(T const& operation){
 operationCount.fetch_add(1);
 struct Signal {HANDLE value=CreateEventW(nullptr,TRUE,FALSE,nullptr);~Signal(){if(value)CloseHandle(value);}};
 auto signal=std::make_shared<Signal>();if(!signal->value)throw hresult_error(HRESULT_FROM_WIN32(GetLastError()));
 operation.Completed([signal](auto const&,auto const&){SetEvent(signal->value);});
 auto remaining=requestDeadline==std::chrono::steady_clock::time_point::max()?5000LL:std::chrono::duration_cast<std::chrono::milliseconds>(requestDeadline-std::chrono::steady_clock::now()).count();
 if(remaining<=0){try{operation.Cancel();}catch(...){}throw std::runtime_error("OPERATION_TIMEOUT");}
 auto wait=WaitForSingleObject(signal->value,static_cast<DWORD>((std::min)(5000LL,remaining)));
 if(wait!=WAIT_OBJECT_0){auto error=wait==WAIT_FAILED?GetLastError():WAIT_TIMEOUT;try{operation.Cancel();}catch(...){}if(error==WAIT_TIMEOUT)throw std::runtime_error("OPERATION_TIMEOUT");throw hresult_error(HRESULT_FROM_WIN32(error));}
 return operation.GetResults();
}
struct Entry {
 GlobalSystemMediaTransportControlsSession session{nullptr};
 com_ptr<::IUnknown> identity;
 std::string id;
 uint64_t generation;
 std::atomic<uint64_t> revision{0};
 std::atomic<uint64_t> mediaRevision{0};
 JsonObject cachedMetadata{nullptr};uint64_t cachedMediaRevision=0;bool cachedCoverRead=false;
 event_token media{},timeline{},playback{};
 bool mediaSubscribed=false,timelineSubscribed=false,playbackSubscribed=false;
 ~Entry(){unsubscribe();}
 void unsubscribe(){if(mediaSubscribed){mediaSubscribed=false;try{session.MediaPropertiesChanged(media);}catch(...){}}if(timelineSubscribed){timelineSubscribed=false;try{session.TimelinePropertiesChanged(timeline);}catch(...){}}if(playbackSubscribed){playbackSubscribed=false;try{session.PlaybackInfoChanged(playback);}catch(...){}} }
};
static std::vector<std::shared_ptr<Entry>> entries;
static uint64_t nextId=0;
static void refresh(GlobalSystemMediaTransportControlsSessionManager const& manager){
 auto source=manager.GetSessions();std::vector<std::shared_ptr<Entry>> current;
 for(auto const& session:source){
  if(current.size()>=MAX_SESSIONS)break;
  auto identity=session.as<::IUnknown>();std::shared_ptr<Entry> entry;
  for(auto const& old:entries)if(old->identity.get()==identity.get()){entry=old;break;}
  if(!entry){
   entry=std::make_shared<Entry>();entry->session=session;entry->identity=identity;entry->generation=++nextId;entry->id="s"+std::to_string(nextId);
   std::weak_ptr<Entry> weak=entry;
   entry->media=session.MediaPropertiesChanged([weak](auto const&,auto const&){if(auto e=weak.lock()){e->revision.fetch_add(1);e->mediaRevision.fetch_add(1);dirty(2);}});entry->mediaSubscribed=true;
   entry->timeline=session.TimelinePropertiesChanged([weak](auto const&,auto const&){if(auto e=weak.lock()){e->revision.fetch_add(1);dirty(4);}});entry->timelineSubscribed=true;
   entry->playback=session.PlaybackInfoChanged([weak](auto const&,auto const&){if(auto e=weak.lock()){e->revision.fetch_add(1);dirty(8);}});entry->playbackSubscribed=true;
  }
  current.push_back(entry);
 }
 for(auto const& old:entries){bool retained=false;for(auto const& e:current)if(e==old)retained=true;if(!retained)old->unsubscribe();}
 entries=std::move(current);
}
static std::shared_ptr<Entry> find(std::string const& id){for(auto const& e:entries)if(e->id==id)return e;throw std::runtime_error("SESSION_GONE");}
static std::string playbackName(GlobalSystemMediaTransportControlsSessionPlaybackStatus status){
 switch(status){case GlobalSystemMediaTransportControlsSessionPlaybackStatus::Playing:return "Playing";case GlobalSystemMediaTransportControlsSessionPlaybackStatus::Paused:return "Paused";case GlobalSystemMediaTransportControlsSessionPlaybackStatus::Stopped:return "Stopped";case GlobalSystemMediaTransportControlsSessionPlaybackStatus::Closed:return "Closed";case GlobalSystemMediaTransportControlsSessionPlaybackStatus::Opened:return "Opened";default:return "Changing";}
}
static JsonObject snapshot(std::shared_ptr<Entry> const& e,bool metadata,bool thumbnail){
 JsonObject out;out.Insert(L"session",text(e->id));out.Insert(L"generation",number(static_cast<double>(e->generation)));out.Insert(L"sourceAppId",str(bounded(e->session.SourceAppUserModelId(),256)));
 auto before=e->revision.load();
 if(metadata){
  auto mediaBefore=e->mediaRevision.load();
  bool cacheHit=e->cachedMetadata&&e->cachedMediaRevision==mediaBefore&&(!thumbnail||e->cachedCoverRead);
  JsonObject fields=cacheHit?e->cachedMetadata:JsonObject();
  if(!cacheHit){
  auto p=awaitResult(e->session.TryGetMediaPropertiesAsync());
  fields.Insert(L"title",str(bounded(p.Title())));fields.Insert(L"artist",str(bounded(p.Artist())));fields.Insert(L"album",str(bounded(p.AlbumTitle())));fields.Insert(L"albumArtist",str(bounded(p.AlbumArtist())));
  fields.Insert(L"metadataTruncated",flag(p.Title().size()>1024||p.Artist().size()>1024||p.AlbumTitle().size()>1024||p.AlbumArtist().size()>1024));
  JsonObject cover;cover.Insert(L"present",flag(static_cast<bool>(p.Thumbnail())));
  if(thumbnail&&p.Thumbnail()){
   auto stream=awaitResult(p.Thumbnail().OpenReadAsync());CloseOnExit<decltype(stream)> closeStream{stream};auto size=stream.Size();cover.Insert(L"streamBytes",ticks(static_cast<int64_t>(size)));cover.Insert(L"contentType",str(bounded(stream.ContentType(),100)));
   if(size>0&&size<=4*1024*1024){
    DataReader reader(stream.GetInputStreamAt(0));CloseOnExit<DataReader> closeReader{reader};auto loaded=awaitResult(reader.LoadAsync(static_cast<uint32_t>(size)));if(loaded!=size)throw std::runtime_error("SHORT_ARTWORK_READ");std::vector<uint8_t> data(loaded);reader.ReadBytes(data);reader.DetachStream();
    uint64_t checksum=1469598103934665603ULL;for(auto b:data){checksum^=b;checksum*=1099511628211ULL;}cover.Insert(L"readBytes",number(loaded));cover.Insert(L"bytesFingerprint",text(std::to_string(checksum)));
    if(data.size()<=131072){auto buffer=Windows::Security::Cryptography::CryptographicBuffer::CreateFromByteArray(data);cover.Insert(L"base64",str(Windows::Security::Cryptography::CryptographicBuffer::EncodeToBase64String(buffer)));}
    stream.Seek(0);auto decoder=awaitResult(BitmapDecoder::CreateAsync(stream));cover.Insert(L"width",number(decoder.PixelWidth()));cover.Insert(L"height",number(decoder.PixelHeight()));cover.Insert(L"imageHeaderDecoded",flag(true));
   }else{cover.Insert(L"boundedRefusal",flag(true));}
  }
  fields.Insert(L"thumbnail",cover);
  if(mediaBefore==e->mediaRevision.load()){e->cachedMetadata=fields;e->cachedMediaRevision=mediaBefore;e->cachedCoverRead=thumbnail;}
  }
  for(auto const& field:fields)out.Insert(field.Key(),field.Value());
  out.Insert(L"metadataCacheHit",flag(cacheHit));
 }
 auto p=e->session.GetPlaybackInfo();auto c=p.Controls();JsonObject caps;
 caps.Insert(L"play",flag(c.IsPlayEnabled()));caps.Insert(L"pause",flag(c.IsPauseEnabled()));caps.Insert(L"toggle",flag(c.IsPlayPauseToggleEnabled()));caps.Insert(L"next",flag(c.IsNextEnabled()));caps.Insert(L"previous",flag(c.IsPreviousEnabled()));caps.Insert(L"seek",flag(c.IsPlaybackPositionEnabled()));caps.Insert(L"repeat",flag(c.IsRepeatEnabled()));caps.Insert(L"shuffle",flag(c.IsShuffleEnabled()));caps.Insert(L"stop",flag(c.IsStopEnabled()));out.Insert(L"capabilities",caps);
 out.Insert(L"playbackStatus",text(playbackName(p.PlaybackStatus())));
 auto repeat=p.AutoRepeatMode();out.Insert(L"repeat",repeat?text(repeat.Value()==MediaPlaybackAutoRepeatMode::Track?"Track":repeat.Value()==MediaPlaybackAutoRepeatMode::List?"List":"None"):JsonValue::CreateNullValue());
 auto shuffle=p.IsShuffleActive();out.Insert(L"shuffle",shuffle?flag(shuffle.Value()):JsonValue::CreateNullValue());auto rate=p.PlaybackRate();out.Insert(L"playbackRate",rate&&std::isfinite(rate.Value())?number(rate.Value()):JsonValue::CreateNullValue());
 auto t=e->session.GetTimelineProperties();JsonObject time;
 time.Insert(L"start100ns",ticks(t.StartTime().count()));time.Insert(L"end100ns",ticks(t.EndTime().count()));time.Insert(L"position100ns",ticks(t.Position().count()));time.Insert(L"minSeek100ns",ticks(t.MinSeekTime().count()));time.Insert(L"maxSeek100ns",ticks(t.MaxSeekTime().count()));time.Insert(L"lastUpdatedUtc100ns",ticks(t.LastUpdatedTime().time_since_epoch().count()));time.Insert(L"durationKnown",flag(t.EndTime()>t.StartTime()));out.Insert(L"timeline",time);
 auto after=e->revision.load();out.Insert(L"revisionBefore",number(static_cast<double>(before)));out.Insert(L"revision",number(static_cast<double>(after)));out.Insert(L"stale",flag(before!=after));return out;
}
static int64_t parseTicks(JsonObject const& obj){auto s=to_string(obj.GetNamedString(L"position100ns"));if(s.empty()||s.size()>19||(s.size()>1&&s[0]=='0')||s.find_first_not_of("0123456789")!=std::string::npos)throw std::runtime_error("INVALID_TIMECODE");uint64_t n=0;for(auto ch:s){auto d=static_cast<unsigned>(ch-'0');if(n>(static_cast<uint64_t>((std::numeric_limits<int64_t>::max)())-d)/10)throw std::runtime_error("INVALID_TIMECODE");n=n*10+d;}return static_cast<int64_t>(n);}
static std::shared_ptr<Entry> scopedEntry(JsonObject const& request){
 auto e=find(to_string(request.GetNamedString(L"session")));
 auto generation=request.GetNamedNumber(L"generation");
 if(!std::isfinite(generation)||generation<1||generation>9007199254740991.0||generation!=std::floor(generation)||generation!=static_cast<double>(e->generation))throw std::runtime_error("STALE_SESSION_GENERATION");
 return e;
}
static JsonObject control(std::shared_ptr<Entry> const& e,JsonObject const& request,bool forceAllowed){
 auto action=to_string(request.GetNamedString(L"action"));bool result;
 auto c=e->session.GetPlaybackInfo().Controls();
 bool supported=action=="play"?c.IsPlayEnabled():action=="pause"?c.IsPauseEnabled():action=="toggle"?c.IsPlayPauseToggleEnabled():action=="next"?c.IsNextEnabled():action=="previous"?c.IsPreviousEnabled():action=="seek"?c.IsPlaybackPositionEnabled():action=="repeat"?c.IsRepeatEnabled():action=="shuffle"?c.IsShuffleEnabled():false;
 bool force=request.GetNamedBoolean(L"researchForceUnsupported",false);
 if(force&&!forceAllowed)throw std::runtime_error("RESEARCH_FORCE_DISABLED");
 if(!supported&&!force)throw std::runtime_error("UNSUPPORTED_CAPABILITY");
 if(action=="play")result=awaitResult(e->session.TryPlayAsync());
 else if(action=="pause")result=awaitResult(e->session.TryPauseAsync());
 else if(action=="toggle")result=awaitResult(e->session.TryTogglePlayPauseAsync());
 else if(action=="next")result=awaitResult(e->session.TrySkipNextAsync());
 else if(action=="previous")result=awaitResult(e->session.TrySkipPreviousAsync());
 else if(action=="seek"){auto position=parseTicks(request);auto t=e->session.GetTimelineProperties();if(t.MaxSeekTime()<t.MinSeekTime()||position<t.MinSeekTime().count()||position>t.MaxSeekTime().count())throw std::runtime_error("SEEK_OUTSIDE_TIMELINE");result=awaitResult(e->session.TryChangePlaybackPositionAsync(position));}
 else if(action=="repeat"){
  auto value=to_string(request.GetNamedString(L"mode"));if(value!="None"&&value!="Track"&&value!="List")throw std::runtime_error("INVALID_REPEAT");
  result=awaitResult(e->session.TryChangeAutoRepeatModeAsync(value=="Track"?MediaPlaybackAutoRepeatMode::Track:value=="List"?MediaPlaybackAutoRepeatMode::List:MediaPlaybackAutoRepeatMode::None));
 }else if(action=="shuffle")result=awaitResult(e->session.TryChangeShuffleActiveAsync(request.GetNamedBoolean(L"enabled")));
 else throw std::runtime_error("UNSUPPORTED_COMMAND");
 JsonObject out;out.Insert(L"accepted",flag(result));out.Insert(L"action",text(action));out.Insert(L"session",text(e->id));out.Insert(L"generation",number(static_cast<double>(e->generation)));out.Insert(L"confirmationRequired",flag(true));out.Insert(L"researchForced",flag(force));return out;
}
static bool readLine(std::string& line){line.clear();char ch;while(std::cin.get(ch)){if(ch=='\n'){if(!line.empty()&&line.back()=='\r')line.pop_back();return true;}if(line.size()>=MAX_LINE)throw std::runtime_error("INPUT_BOUND");line.push_back(ch);}return !line.empty();}
struct EntriesCleanup { ~EntriesCleanup(){entries.clear();} };
struct ManagerSubscriptions {
 GlobalSystemMediaTransportControlsSessionManager manager;
 event_token sessions{},current{};bool hasSessions=false,hasCurrent=false;
 ~ManagerSubscriptions(){if(hasSessions)try{manager.SessionsChanged(sessions);}catch(...){}if(hasCurrent)try{manager.CurrentSessionChanged(current);}catch(...){}}
};
struct EventWorker {
 std::thread worker;
 EventWorker():worker([]{
  try{Apartment apartment;while(true){
   uint64_t mask,sequence;
   {std::unique_lock<std::mutex> lock(dirtyMutex);dirtySignal.wait(lock,[]{return stopping||(watching&&dirtyMask!=0);});if(stopping)break;
    dirtySignal.wait_for(lock,50ms,[]{return stopping||!watching;});if(stopping)break;if(!watching)continue;mask=dirtyMask;dirtyMask=0;sequence=dirtySequence;}
   JsonObject event;event.Insert(L"v",number(1));event.Insert(L"event",text("dirty"));event.Insert(L"kindMask",number(static_cast<double>(mask)));event.Insert(L"sequence",number(static_cast<double>(sequence)));send(event);
  }}catch(...){stopEvents();}
 }){}
 ~EventWorker(){stopEvents();if(worker.joinable())worker.join();}
};
static void validateUtf8(std::string const& line){if(!line.empty()&&!MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,line.data(),static_cast<int>(line.size()),nullptr,0))throw std::runtime_error("INVALID_UTF8");}
static void validateId(hstring const& id){if(id.empty()||id.size()>80)throw std::runtime_error("INVALID_ID");for(auto c:id)if(!((c>='a'&&c<='z')||(c>='A'&&c<='Z')||(c>='0'&&c<='9')||c=='_'||c=='-'))throw std::runtime_error("INVALID_ID");}
static int run(bool controlsAllowed,bool forceAllowed){
  // Declare apartment first: every local WinRT object is released before uninitialization.
  Apartment apartment;
  auto started=std::chrono::steady_clock::now();auto manager=awaitResult(GlobalSystemMediaTransportControlsSessionManager::RequestAsync());
  EntriesCleanup entriesCleanup;ManagerSubscriptions subscriptions{manager};
  subscriptions.sessions=manager.SessionsChanged([](auto const&,auto const&){dirty(1);});subscriptions.hasSessions=true;
  subscriptions.current=manager.CurrentSessionChanged([](auto const&,auto const&){dirty(16);});subscriptions.hasCurrent=true;refresh(manager);
  EventWorker events;
  JsonObject ready;ready.Insert(L"v",number(1));ready.Insert(L"event",text("ready"));ready.Insert(L"pid",number(GetCurrentProcessId()));ready.Insert(L"protocol",text("ExpertMusic-GSMTC-JSONL-1"));ready.Insert(L"startupMs",number(std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-started).count()));ready.Insert(L"controlsAllowed",flag(controlsAllowed));ready.Insert(L"scopedSnapshotRequired",flag(true));send(ready);
  std::string line;
  while(true){
   try{if(!readLine(line))break;}catch(...){return 3;}
   Deadline deadline;JsonObject response;response.Insert(L"v",number(1));response.Insert(L"id",JsonValue::CreateNullValue());bool quit=false;
   try{
    validateUtf8(line);auto request=JsonObject::Parse(to_hstring(line));auto id=request.GetNamedString(L"id");validateId(id);response.Insert(L"id",str(id));if(request.GetNamedNumber(L"v")!=1)throw std::runtime_error("PROTOCOL_VERSION");
    auto op=to_string(request.GetNamedString(L"op"));JsonObject result;
    if(op=="list"||op=="snapshot"){
     if(op=="snapshot"&&!request.HasKey(L"session"))throw std::runtime_error("SCOPED_SNAPSHOT_REQUIRED");
     refresh(manager);JsonArray sessions;
     if(request.HasKey(L"session")){sessions.Append(snapshot(scopedEntry(request),op=="snapshot",request.GetNamedBoolean(L"thumbnail",false)));}
     else for(auto const& e:entries)sessions.Append(snapshot(e,false,false));
     result.Insert(L"sessions",sessions);result.Insert(L"truncated",flag(manager.GetSessions().Size()>MAX_SESSIONS));
     auto current=manager.GetCurrentSession();JsonValue currentId=JsonValue::CreateNullValue();if(current){auto identity=current.as<::IUnknown>();for(auto const& e:entries)if(e->identity.get()==identity.get())currentId=text(e->id);}result.Insert(L"currentSession",currentId);
    }else if(op=="command"){
     if(!controlsAllowed)throw std::runtime_error("CONTROL_DISABLED");
     refresh(manager);result=control(scopedEntry(request),request,forceAllowed);
    }else if(op=="watch"){auto enabled=request.GetNamedBoolean(L"enabled");setWatching(enabled);result.Insert(L"watching",flag(enabled));}
    else if(op=="ping"){std::lock_guard<std::mutex> lock(dirtyMutex);result.Insert(L"operations",number(static_cast<double>(operationCount.load())));result.Insert(L"dirtySequence",number(static_cast<double>(dirtySequence)));result.Insert(L"watching",flag(watching));}
    else if(op=="quit"){result.Insert(L"stopping",flag(true));quit=true;}
    else throw std::runtime_error("UNSUPPORTED_OPERATION");
    response.Insert(L"ok",flag(true));response.Insert(L"result",result);
   }catch(hresult_error const& e){response.Insert(L"ok",flag(false));response.Insert(L"error",text("WINRT_ERROR"));response.Insert(L"hresult",text(std::to_string(static_cast<int32_t>(e.code()))));}
   catch(std::exception const& e){response.Insert(L"ok",flag(false));response.Insert(L"error",text(e.what()));}
   if(to_string(response.Stringify()).size()>MAX_OUTPUT){JsonObject failure;failure.Insert(L"v",number(1));failure.Insert(L"id",response.GetNamedValue(L"id"));failure.Insert(L"ok",flag(false));failure.Insert(L"error",text("OUTPUT_BOUND"));send(failure);}else send(response);
   if(quit)break;
  }
  return 0;
}
static int selfTest(){
 Apartment apartment;
 auto pair=hstring(std::wstring(1023,L'a')+L"\xd83d\xde00");if(bounded(pair).size()!=1023)throw std::runtime_error("SURROGATE_BOUND_TEST");
 auto invalid=hstring(std::wstring(1,0xd800));if(bounded(invalid)!=hstring(L"\xfffd"))throw std::runtime_error("SURROGATE_SANITIZE_TEST");
 JsonObject time;time.Insert(L"position100ns",text("9223372036854775807"));if(parseTicks(time)!=(std::numeric_limits<int64_t>::max)())throw std::runtime_error("TIMECODE_TEST");
 for(int i=0;i<200;++i){{std::lock_guard<std::mutex> lock(dirtyMutex);stopping=false;watching=false;dirtyMask=0;}EventWorker worker;setWatching(true);dirty(1);setWatching(false);}
 JsonObject result;result.Insert(L"v",number(1));result.Insert(L"selfTest",text("PURE_UNICODE_TIMECODE_AND_200_WORKER_RETIREMENTS"));result.Insert(L"ok",flag(true));send(result);return 0;
}
int main(int argc,char** argv){
 try{
  bool controlsAllowed=false,forceAllowed=false,pure=false;
  for(int i=1;i<argc;++i){std::string arg=argv[i];if(arg=="--allow-controls")controlsAllowed=true;else if(arg=="--allow-research-force")forceAllowed=true;else if(arg=="--self-test")pure=true;else return 4;}
  if(forceAllowed&&!controlsAllowed)return 4;
  return pure?selfTest():run(controlsAllowed,forceAllowed);
 }catch(...){return 2;}
}
