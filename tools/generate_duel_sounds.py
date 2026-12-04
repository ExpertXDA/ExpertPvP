"""Author and render original procedural notification presets through ExpertSound."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import uuid

ROOT=Path(__file__).resolve().parents[1]

def tone(id,start,length,hz,gain,release,pan=0):
    return {'id':id,'start_s':start,'length_s':length,'gain_db':gain,'pan':pan,
            'source':{'type':'sine','frequency_hz':hz,'phase_rad':0},
            'envelope':{'attack_s':.012,'release_s':release},'effects':[]}

def texture(id,start,length,source,gain,attack,release,effects=None,pan=0):
    layer=tone(id,start,length,440,gain,release,pan)
    layer['source']=source;layer['envelope']['attack_s']=attack;layer['effects']=effects or []
    return layer

def fall(id,start,length,high,low,gain):
    return texture(id,start,length,{'type':'chirp','start_hz':high,'end_hz':low,'curve':'exponential'},gain,.003,length-.008)

def noise(id,start,length,gain,attack,release,cutoff,pan=0):
    return texture(id,start,length,{'type':'noise','colour':'pink'},gain,attack,release,
                   [{'id':'tone_filter','type':'lowpass','cutoff_hz':cutoff,'order':2}],pan)

def combat_presets():
    ring=texture('steel_modes',.008,.95,{'type':'resonator_bank','modes':[
        {'frequency_hz':hz,'decay_s':decay,'amplitude':amp,'phase_rad':0}
        for hz,decay,amp in [(540,.19,1),(883,.28,.72),(1270,.34,.48),(1920,.22,.30),(3210,.12,.16)]]},-15,.001,.70)
    surge=noise('air_rise',0,.39,-12,.28,.10,4000,-.15)
    energy=texture('energy_body',.28,.54,{'type':'fm','carrier_hz':146.83,'modulator_hz':73.415,'index':3.2},-19,.007,.48,
                   [{'id':'body_filter','type':'lowpass','cutoff_hz':2100,'order':2}])
    horns=[]
    for i,(hz,at) in enumerate([(146.83,.03),(220,.06),(293.66,.09)]):
        horns.append(texture('brass_'+str(i),at,.71,{'type':'bandlimited_saw','frequency_hz':hz,'phase_rad':0},-24,.055,.50,
                     [{'id':'warm_filter','type':'lowpass','cutoff_hz':1650,'order':2},
                      {'id':'room','type':'reverb','feedback':.24,'wet':.18,'damping_hz':2200}],(i-1)*.12))
    return {
        'arena_strike':('Удар арены',1.15,[noise('steel_contact',0,.055,-12,.001,.052,7600),ring,
                        fall('impact_body',0,.34,170,55,-10),noise('weight',.01,.24,-19,.003,.23,720)]),
        'battle_drum':('Боевые барабаны',1.15,[fall('drum_first',0,.28,155,61,-10),noise('skin_first',0,.10,-17,.002,.095,1350),
                        fall('drum_second',.24,.49,145,46,-8),noise('skin_second',.24,.17,-16,.002,.165,1100),
                        tone('drum_room',.26,.60,92,-23,.55)]),
        'energy_surge':('Энергетический прорыв',1.25,[surge,energy,fall('energy_impact',.28,.48,210,63,-10),
                        noise('energy_crack',.28,.075,-15,.001,.073,6300,.15),tone('afterglow',.30,.64,587.33,-29,.59)]),
        'round_fanfare':('Начало сражения',1.40,[*horns,fall('fanfare_weight',0,.43,150,55,-11),
                        noise('fanfare_attack',.015,.12,-20,.004,.115,2600),tone('fanfare_low',.04,.73,73.415,-22,.64)])
    }

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--skill-dir',type=Path,required=True)
    parser.add_argument('--group',choices=['all','combat'],default='all');args=parser.parse_args()
    engine=args.skill_dir/'engine/render.py';assert engine.is_file()
    recipes=ROOT/'sound-design/recipes';recipes.mkdir(parents=True,exist_ok=True)
    sounds=ROOT/'src/main/resources/assets/expertpvp/sounds/duel';sounds.mkdir(parents=True,exist_ok=True)
    run=uuid.uuid4().hex
    output=Path(os.environ['LOCALAPPDATA'])/'ExpertPvP-QA'/('sound-render-'+run);output.mkdir(parents=True)
    evidence=ROOT/'verification/sound-design'/run;evidence.mkdir(parents=True)
    sweep=tone('rising_air',0,.48,380,-19,.15)
    sweep['source']={'type':'chirp','start_hz':380,'end_hz':1180,'curve':'exponential'}
    presets={
        'soft_ping':('Мягкий двойной пинг',.64,[tone('first',0,.25,660,-13,.20),tone('second',.14,.39,880,-15,.31),tone('warmth',0,.28,330,-26,.22)]),
        'glass_call':('Стеклянный перелив',.86,[tone('glass_a',0,.66,1046.5,-17,.60,-.12),tone('glass_b',.07,.66,1568,-23,.60,.12),tone('body',.02,.40,523.25,-23,.35)]),
        'ready_sweep':('Нарастающий сигнал',.80,[sweep,tone('arrival',.32,.36,1174.66,-17,.29),tone('ground',.32,.38,587.33,-22,.31)]),
        'low_pulse':('Низкий импульс',.70,[tone('body_a',0,.30,220,-12,.24),tone('body_b',.19,.38,329.63,-14,.31),tone('definition',.19,.23,659.26,-25,.18)])
    }
    presets.update(combat_presets())
    summary=ROOT/'verification/sound-design/results.json'
    summaries=json.loads(summary.read_text(encoding='utf-8'))['presets'] if args.group=='combat' else {}
    definitions={'duel.'+id:{'subtitle':'expertpvp.subtitle.duel','sounds':[{'name':'expertpvp:duel/'+id,'stream':False}]} for id in presets}
    for index,(id,(label,duration,layers)) in enumerate(presets.items()):
        if args.group=='combat' and id not in combat_presets():continue
        recipe={'schema_version':'1.0.0','id':'expertpvp_'+id,'revision':1,'seed':291700+index,
                'label':label,'purpose':'Early duel acceptance notification; original procedural preset.',
                'render':{'sample_rate_hz':48000,'channels':2,'duration_s':duration,'tail_s':0,'loop':False},
                'layers':layers,'master':{'mode':'peak_guard','sample_peak_ceiling_dbfs':-6,'true_peak_target_dbtp':-1,'true_peak_if_available':True},
                'exports':['wav_pcm24','ogg_vorbis'],
                'provenance':{'status':'ORIGINAL_PROCEDURAL','recipe_author':'ExpertPvP / ExpertSound','source_assets':[]}}
        source=recipes/(id+'.json');source.write_text(json.dumps(recipe,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        rendered=output/id
        with (output/(id+'.log')).open('w',encoding='utf-8') as log:
            subprocess.run([sys.executable,str(engine),str(source),str(rendered)],check=True,stdout=log,stderr=subprocess.STDOUT)
        manifest=json.loads((rendered/'manifest.json').read_text(encoding='utf-8'))
        assert manifest['status'] in ['succeeded','partial'] and not manifest['failed_profiles'],manifest
        ogg=next(a for a in manifest['artifacts'] if a['profile']=='ogg_vorbis')
        assert ogg['codec']=='vorbis' and ogg['clipped_samples']==0 and ogg['frames']>0
        assert abs(ogg['frames']-manifest['frames_expected'])<=256,'Unexpected Ogg frame discrepancy'
        assert ogg['decoder_checks']['libsndfile']['frames']==manifest['frames_expected']
        target=sounds/(id+'.ogg');shutil.copyfile(rendered/'sound.ogg',target)
        assert hashlib.sha256(target.read_bytes()).hexdigest()==ogg['sha256']
        shutil.copytree(rendered,evidence/id)
        shutil.copyfile(output/(id+'.log'),evidence/(id+'.log'))
        summaries[id]={'status':manifest['status'],'durationSeconds':duration,'ogg':ogg,'warnings':manifest['warnings'],'evidence':str((evidence/id).relative_to(ROOT))}
    (sounds.parents[1]/'sounds.json').write_text(json.dumps(definitions,indent=2)+'\n',encoding='utf-8')
    report={'renderer':'ExpertSound 0.30.1','presets':summaries,'limitation':'Procedural synthesis; no artistic listening or physical-device playback claimed. Ogg decoder differences are reported per preset.'}
    (ROOT/'verification/sound-design/results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(json.dumps({k:{'status':v['status'],'warnings':v['warnings']} for k,v in summaries.items()},ensure_ascii=True,indent=2))

if __name__=='__main__':main()
