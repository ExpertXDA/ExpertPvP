"""Render ExpertPvP's original notification tones from oscillators, then encode Vorbis."""
from pathlib import Path
import math
import random
import struct
import subprocess
import tempfile
import wave

RATE = 24000
OUT = Path(__file__).resolve().parents[1] / "src/main/resources/assets/expertpvp/sounds"

def synth(kind, t, noise):
    tau = math.tau
    if kind == "health":
        pulse=t if t<.12 else t-.12
        return math.exp(-pulse*21)*(math.sin(tau*(390*pulse-440*pulse*pulse))+.4*math.sin(tau*601*pulse))
    if kind == "hunger":
        return math.exp(-t*14)*(math.sin(tau*(510*t+370*t*t))+.22*math.sin(tau*1020*t))
    return math.exp(-t*15)*(math.sin(tau*1090*t)+.5*math.sin(tau*1739*t)+.2*math.sin(tau*2623*t)+.15*noise)

OUT.mkdir(parents=True,exist_ok=True)
with tempfile.TemporaryDirectory(prefix="expertpvp-audio-") as scratch:
    for kind, length in [("health",.29),("hunger",.27),("durability",.31)]:
        source=Path(scratch)/(kind+".wav")
        randomizer=random.Random(571)
        with wave.open(str(source),"wb") as out:
            out.setparams((1,2,RATE,0,"NONE","not compressed"))
            samples=[]
            for i in range(round(RATE*length)):
                t=i/RATE
                attack=t if kind!="health" or t<.12 else t-.12
                envelope=min(1,attack/.009,(length-t)/.027)
                value=.53*envelope*synth(kind,t,randomizer.uniform(-1,1))
                samples.append(struct.pack("<h",round(32767*max(-1,min(1,value)))))
            out.writeframes(b"".join(samples))
        subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-i",str(source),
                        "-map_metadata","-1","-c:a","libvorbis","-q:a","5",str(OUT/("warning_"+kind+".ogg"))],check=True)
