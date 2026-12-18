"""Render the original offline test reels. Run from repo root with pillow, numpy and imageio-ffmpeg."""
import math
import os
import random
import subprocess
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw, ImageFont
import imageio_ffmpeg

root = Path("app/src/androidTest/assets/fixtures")
art = root
art.mkdir(parents=True, exist_ok=True)
ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
w, h = 1280, 720
palettes = [
    ("101433", "a3445a", "ffa05f", "ffc977", "e53e23", "110f22"),
    ("05142a", "0e6479", "65e5cf", "d8ffed", "215794", "030c23"),
    ("1d0d32", "91406d", "ff965d", "ffdb92", "ff6754", "170c24"),
    ("2a1832", "d0553f", "ffc87b", "fff2af", "ffc55b", "25132c"),
    ("141931", "284a86", "e5abb5", "f9ece1", "668edc", "070d25"),
    ("150f2d", "533ba6", "e88999", "ffa7db", "805dc4", "120e2c"),
    ("04222d", "128378", "ffcd94", "faf5da", "6be9de", "101e2b"),
    ("210d20", "801043", "fd7955", "ffa60c", "ff4817", "220d24"),
]
def rgb(color):
    return np.array(list(bytes.fromhex(color)),dtype=float)
def ramp(a,b,t):
    return a+(b-a)*t
def scene(i):
    rng = random.Random(460+i)
    sky, mid, light, sun, sunset, ink = map(rgb,palettes[i])
    y,x = np.ogrid[:h,:w]
    cx,cy,r= [(870,268,202),(800,244,142),(828,320,208),(768,220,102),
             (885,204,120),(850,298,205),(814,225,171),(835,300,192)][i]
    d = np.hypot(x-cx,y-cy)
    base=ramp(sky,mid,np.minimum(y/300,1)[:,:,None])
    base=ramp(base,light,np.clip((y-280)/210,0,1)[:,:,None])
    base=base + np.exp(-d[:,:,None]/240) * np.array([43,23,15])
    disc=ramp(sun,sunset,np.clip((y-cy+r)/r/1.7,0,1)[:,:,None])
    if i in (0,1,5,6):
        disc=disc*(0.6+0.4*np.clip((x-cx+r)/r,0,1))[:,:,None]
        disc=disc + (np.sin((x*0.34+y)/36)*7+np.cos((x*0.34+y)/9)*2)[:,:,None]
    base=np.where((d<r)[:,:,None],disc,base)
    base+=np.random.default_rng(i).normal(0,2,(h,w,1))
    img=Image.fromarray(base.clip(0,255).astype('uint8'))
    draw=ImageDraw.Draw(img,"RGBA")
    for _ in range(1200):
        xx,yy=rng.randrange(w),rng.randrange(380)
        if d[yy,xx]>r:
            draw.point((xx,yy),(245,245,251,rng.randrange(35,230)))
    if i in (0,5,6):
        for j in [0,2,7,10,14,17,26,38,53,55,78]:
            line=[]
            for a in range(551):
                angle=math.radians(a*0.5-48)
                dx,dy=(405+j)*math.cos(angle),(31+j*0.1)*math.sin(angle)
                px=cx+dx*0.94+dy*0.34
                py=cy+dy*0.94-dx*0.34
                if dx*dx+dy*dy<r*r and dy<0:
                    if line: draw.line(line,(255,239,210,110),2)
                    line=[]
                else:line.append((px,py))
            if line:draw.line(line,(255,234,203,128 if j<53 else 58),2)
    if i in (1,4,7):
        draw.ellipse((cx-278,cy+35,cx-204,cy+109),fill=tuple(sun.astype(int))+(210,))
    for _ in range(115):
        xx,yy=rng.randrange(w),rng.randrange(245,490)
        draw.polygon([(xx-100,yy),(xx+150,yy-rng.randint(1,6)),(xx+12,yy-5)],(252,216,171,22))
    for k in range(6):
        f=np.arange(w)
        noise=sum(np.interp(f, np.arange(0,w+g,g),[rng.uniform(-1,1)*g**0.8 for _ in range(0,w+g,g)]) for g in [3,9,24,65,136,260])
        peaks=400+k*46+noise-abs(f-795)*(0.16 if k<5 else 0.02)
        if k==5:
            peaks=665+noise*0.24-125*np.exp(-((f-835)/127)**2)
        color=tuple(ramp(mid*.75+light*.25,ink, (k+1)/6).astype(int))
        draw.polygon(list(zip(f.tolist(),peaks.tolist()))+[(w,h),(0,h)],color)
        if i in (2,4,7) and k in (1,2,4):
            for xx in range(0,w,18):
                yy=int(peaks[xx])
                ht=rng.randint(10,125)
                draw.rectangle((xx,yy-ht,xx+22,yy+40),color)
                for yy1 in range(yy-ht+4,yy,7):
                    if rng.random()<0.5:draw.line((xx+4,yy1,xx+10,yy1),(255,202,133,106),2)
        elif k in (3,4,5):
            for xx in range(0,w,3):
                if k==5 and abs(xx-835)<175:continue
                yy=int(peaks[xx])
                ht=rng.randint(12,65 if k<5 else 145)
                for n in range(4):
                    width=ht*(n+2)*.025
                    draw.polygon([(xx-width,yy-ht*(.5-n*.21)),(xx,yy-ht*(1-n*.19)),(xx+width,yy-ht*(.5-n*.21))],color)
    a=830
    b=int(peaks[a])+3
    c=tuple(ink.astype(int))
    if i in (1,3,4):
        draw.polygon([(a-18,b),(a-9,b-85),(a+10,b-85),(a+17,b)],c)
        draw.rectangle((a-14,b-97,a+14,b-82),c)
        draw.rectangle((a-10,b-94,a+10,b-86),"#ffebc5")
        draw.polygon([(a-16,b-97),(a,b-112),(a+16,b-97)],c)
    else:
        draw.ellipse((a-6,b-62,a+6,b-50),c)
        draw.polygon([(a-9,b-49),(a+7,b-51),(a+13,b-18),(a-16,b-19)],c)
        draw.line((a-6,b-20,a-10,b+4),c,5)
        draw.line((a+4,b-20,a+7,b+4),c,5)
        draw.polygon([(a-5,b-50),(a-43,b-56),(a-69,b-46),(a-39,b-51),(a-5,b-44)],"#ff5934")
    return img
def movie(i):
    bg=scene(i)
    bg.save(art/f"sky{i}.webp",quality=94)
    dur=36 if i in (0,7) else 22
    sound=[]
    for f in [110+i*9,165+i*7]:
        sound+=["-f","lavfi","-i",f"aevalsrc=0.07*(sin(2*PI*{f}*t)+sin(PI*{3*f}*t)+sin(PI*{4*f}*t))*sin(PI*t/6):s=44100"]
    cmd=[ffmpeg,"-loglevel","error","-y","-f","rawvideo","-pix_fmt","rgb24","-s","1280x720","-r","20","-i","-"]+sound+[
        "-map","0:v","-map","1:a","-map","2:a","-metadata:s:a:0","language=rus","-metadata:s:a:1","language=eng",
        "-t",str(dur),"-c:v","libx264","-threads","3","-crf","23","-preset","veryfast","-pix_fmt","yuv420p","-g","40",
        "-c:a","aac","-b:a","48k","-movflags","+faststart",str(root/f"orbit{i}.mp4")]
    proc=subprocess.Popen(cmd,stdin=subprocess.PIPE)
    for frame in range(20*dur):
        im=bg.copy()
        draw=ImageDraw.Draw(im,"RGBA")
        t=frame/20
        for n in range(5):
            x=1430-((t*(210+n*28)+n*322)%1680)
            y=(85*n+30)+(1430-x)*0.18
            for j in range(36):
                draw.line((x+j*4,y-j*.72,x+j*4+4,y-j*.72-.72),(255,242,219,int(220*(1-j/36)**3)),2)
            draw.ellipse((x-2,y-2,x+2,y+2),"#fff5db")
        for n in range(90):
            x=(n*127+t*(14+n%33))%w
            y=(n*251+15*math.sin(n+t)-t*33)%h
            size=1+n%4
            draw.ellipse((x,y,x+size,y+size),(255,229,182,int(90+80*math.sin(t+n))))
        proc.stdin.write(im.tobytes())
    proc.stdin.close()
    assert proc.wait()==0

def audio_fixtures():
    # The 5.1 sample is silent outside the center channel, where dialogue is usually mixed.
    cases = [
        ("sine=frequency=480:sample_rate=48000:duration=2", ["-ac", "2"], "ac3", "128k", "stereo.ac3"),
        ("aevalsrc=0|0|0.08*sin(2*PI*440*t)|0|0|0:s=48000:d=2:c=5.1", [], "eac3", "256k", "center.eac3"),
    ]
    for source, channels, codec, rate, output in cases:
        subprocess.run(
            [ffmpeg, "-loglevel", "error", "-y", "-f", "lavfi", "-i", source,
             *channels, "-c:a", codec, "-b:a", rate, str(root / output)],
            check=True,
        )


if __name__=="__main__":
    audio_fixtures()
    for i in range(len(palettes)):
        movie(i)
