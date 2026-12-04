package dev.expertpvp.duel;

import java.util.*;

public final class DuelText {
    private DuelText(){ }
    public record MatchResult(List<String> numbers,List<String> names,boolean selfMatched){
        public MatchResult{numbers=List.copyOf(numbers);names=List.copyOf(names);}
    }
    public static String clean(String raw){
        if(raw==null)return "";
        StringBuilder out=new StringBuilder();boolean space=false;
        for(int i=0;i<raw.length()&&out.length()<256;i++){
            char c=raw.charAt(i);
            if(c=='§'&&i+1<raw.length()){i++;continue;}
            if(Character.isWhitespace(c)){space=out.length()>0;continue;}
            if(Character.isISOControl(c))continue;
            if(space){out.append(' ');space=false;}out.append(c);
        }
        return out.toString().strip();
    }
    public static boolean playerLine(String raw){
        String text=clean(raw);
        if(text.startsWith("<"))return true;
        if(text.startsWith("[")&&(text.contains(" -> ")||text.contains(" → ")||text.contains("'s Party] <")))return true;
        return text.matches("^\\[(?:Lobby|Game|Spectator)]\\s*<.*");
    }
    public static String suggestedPattern(String text,String self,DuelEvent.Role role){
        String value=clean(text);
        if(self!=null&&!self.isBlank())value=value.replace(self,"{self}");
        if(role!=DuelEvent.Role.NONE&&!(role==DuelEvent.Role.MATCH_START&&value.matches("[1-5]"))){
            var numbers=java.util.regex.Pattern.compile("(?<![\\p{L}\\d_])\\d{1,8}(?![\\p{L}\\d_])").matcher(value);
            StringBuilder out=new StringBuilder();int end=0;
            while(numbers.find()){
                out.append(value,end,numbers.start());String before=value.substring(0,numbers.start()).toLowerCase(Locale.ROOT);
                boolean firstRound=role==DuelEvent.Role.MATCH_START&&numbers.group().equals("1")&&(before.endsWith("round ")||before.endsWith("раунд "));
                out.append(firstRound?numbers.group():"{number}");end=numbers.end();
            }
            out.append(value.substring(end));value=out.toString();
        }
        return value;
    }
    /** Limited placeholders, never an arbitrary regular expression from a profile. */
    public static final class Matcher {
        private final List<String> parts=new ArrayList<>();
        private final boolean template;
        public Matcher(String pattern,boolean template){
            this.template=template;
            if(pattern==null||pattern.isBlank()||pattern.length()>256)throw new IllegalArgumentException("pattern_empty");
            String lower=clean(pattern).toLowerCase(Locale.ROOT);
            if(!template){parts.add(lower);return;}
            int cursor=0,wildcards=0;
            while(cursor<lower.length()){
                int start=lower.indexOf('{',cursor);
                if(start<0){parts.add(lower.substring(cursor));break;}
                if(start>cursor)parts.add(lower.substring(cursor,start));
                int end=lower.indexOf('}',start);
                if(end<0)throw new IllegalArgumentException("pattern_braces");
                String token=lower.substring(start,end+1);
                if(!List.of("{self}","{number}","{name}","{text}").contains(token))throw new IllegalArgumentException("pattern_token");
                if(token.equals("{text}")&&++wildcards>1)throw new IllegalArgumentException("pattern_wildcard");
                parts.add(token);cursor=end+1;
                if(parts.size()>24)throw new IllegalArgumentException("pattern_complex");
            }
            for(int i=0;i<parts.size()-1;i++)if(parts.get(i).equals("{text}")&&parts.get(i+1).startsWith("{"))
                throw new IllegalArgumentException("pattern_wildcard");
        }
        public boolean matches(String input,String self,boolean exact){
            return matchResult(input,self,exact)!=null;
        }
        /** Same bounded parser, now exposing only its already validated placeholder captures. */
        public MatchResult matchResult(String input,String self,boolean exact){
            String text=clean(input).toLowerCase(Locale.ROOT),name=self==null?"":self.toLowerCase(Locale.ROOT);
            if(!template){
                String literal=parts.getFirst().replace("{self}",name);
                boolean own=parts.getFirst().contains("{self}");
                if(own&&name.isBlank())return null;
                return (exact?text.equals(literal):text.contains(literal))?new MatchResult(List.of(),List.of(),own):null;
            }
            int[] numberStart=new int[24],numberEnd=new int[24],nameStart=new int[24],nameEnd=new int[24];
            for(int start=0;start<=text.length();start++){
                int at=start,numbers=0,names=0;boolean valid=true,own=false;
                for(int i=0;i<parts.size();i++){
                    String part=parts.get(i);
                    if(part.equals("{self}")){
                        if(name.isEmpty()||!text.startsWith(name,at)){valid=false;break;}at+=name.length();own=true;
                    }else if(part.equals("{number}")||part.equals("{name}")){
                        int begin=at,max=part.equals("{number}")?8:16;
                        while(at<text.length()&&at-begin<max){
                            char c=text.charAt(at);
                            if(part.equals("{number}")?!Character.isDigit(c):!(c>='a'&&c<='z'||c>='0'&&c<='9'||c=='_'))break;
                            at++;
                        }
                        if(at==begin){valid=false;break;}
                        if(part.equals("{number}")){numberStart[numbers]=begin;numberEnd[numbers++]=at;}
                        else{nameStart[names]=begin;nameEnd[names++]=at;}
                    }else if(part.equals("{text}")){
                        if(i==parts.size()-1){at=text.length();continue;}
                        int next=text.indexOf(parts.get(i+1),at);
                        if(next<0){valid=false;break;}at=next;
                    }else{
                        if(!text.startsWith(part,at)){valid=false;break;}at+=part.length();
                    }
                }
                if(valid&&(!exact||start==0&&at==text.length())){
                    List<String> values=new ArrayList<>(numbers),identities=new ArrayList<>(names);
                    for(int i=0;i<numbers;i++)values.add(text.substring(numberStart[i],numberEnd[i]));
                    for(int i=0;i<names;i++)identities.add(text.substring(nameStart[i],nameEnd[i]));
                    return new MatchResult(values,identities,own);
                }
                if(exact)break;
            }
            return null;
        }
    }
}
