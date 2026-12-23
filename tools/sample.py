"""Render the original looping demo clip with Pillow, NumPy and ffmpeg."""
import math
import random
import subprocess
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

W, H, LAKE = 960, 720, 444
rng = random.Random(7)
sin, cos, tau = math.sin, math.cos, math.tau
out = Path(__file__).resolve().parents[1] / "demo/src/main/res/raw/dusk.mp4"
sky = Image.new("RGB", (W, LAKE))
pen = ImageDraw.Draw(sky)
stops = [(0, (92, 73, 155)), (130, (224, 100, 135)), (265, (255, 151, 105)), (443, (255, 224, 135))]
for (a, c), (b, d) in zip(stops, stops[1:]):
    for y in range(a, b + 1):
        pen.line((0, y, W, y), tuple(round(i + (j-i)*(y-a)/(b-a)) for i,j in zip(c,d)))
for r in range(166, 75, -1):
    ImageDraw.Draw(sky, "RGBA").ellipse((373-r,228-r,373+r,228+r), (255,190,99,3))
pen.ellipse((297,152,449,304), "#fff1b0")
for _ in range(42):
    x, y = rng.randint(0,W), rng.randint(70,285)
    w = rng.randint(45,270)
    ImageDraw.Draw(sky, "RGBA").polygon([(x-w,y),(x-15,y-rng.randrange(1,8)),(x+w//3,y)], (255,199,142,75))

def pine(draw,x,y,h,color):
    draw.line((x,y-h,x,y),color,max(1,int(h/38)))
    for j in range(4,19):
        k=j/20
        width=h*k*.22
        top=y-h+k*h
        draw.polygon([(x-width,top),(x,top-h*.26),(x+width,top),(x,top-h*.04)],color)

def ridge(points,color,trees=0):
    last=0
    for x in range(W):
        last=last*.92+rng.uniform(-2,2)
        y=np.interp(x,*zip(*points))+last
        pen.line((x,y,x,LAKE),color)
        if trees and rng.random()<.4:
            pine(pen,x,y+4,rng.uniform(6,trees),color)

ridge([(0,225),(190,303),(340,310),(470,258),(550,287),(681,185),(755,236),(797,227),(960,302)],"#bd5979")
ridge([(0,272),(175,316),(303,373),(518,311),(606,340),(780,252),(960,209)],"#884673")
ridge([(0,228),(178,310),(271,330),(450,404),(580,371),(765,350),(960,295)],"#523962",19)
ridge([(0,302),(180,365),(350,425),(490,437),(685,392),(799,374),(960,340)],"#302b50",34)
for x in [689,705,772,793,812,869,910,926]:
    pine(pen,x,397,rng.uniform(53,131),"#222341")
for x in range(140):
    y=430-x*.28
    pen.line((x,y,x,LAKE),"#1c203c")
    if x%5==0: pine(pen,x,y+6,rng.uniform(25,60),"#1c203c")

front=Image.new("RGBA",(W,H))
p=ImageDraw.Draw(front)
for side in (1,-1):
    for i in range(300):
        x=i if side==1 else W-i
        y=H-150*(1-i/300)**2 + 8*sin(i/17)
        p.line((x,y,x,H),"#11192c")
        if i<202 and i%18==0: pine(p,x,y+8,rng.uniform(40,240)*(1-i/240),"#11192c")
for x,y,h in [(12,636,444),(84,637,317),(916,620,412),(957,619,346),(865,630,240)]:
    pine(p,x,y,h,"#11192c")

clip = subprocess.Popen(["ffmpeg","-loglevel","error","-y","-f","rawvideo","-pix_fmt","rgb24",
    "-s","960x720","-r","24","-i","-","-c:v","libx264","-crf","18","-pix_fmt","yuv420p",
    "-movflags","+faststart",str(out)],stdin=subprocess.PIPE)
water=np.arange(H-LAKE)
for frame in range(192):
    t=tau*frame/192
    pic=Image.new("RGB",(W,H))
    pic.paste(sky)
    d=ImageDraw.Draw(pic)
    for i,(x,y,r) in enumerate([(510,144,15),(567,123,12),(617,141,9),(534,94,7),(585,165,6)]):
        x=(x+frame*5+100)%960-100
        y+=9*sin(t+i)
        wing=r*(.24+.37*sin(6*t+i))
        d.line([(x-r,y-wing),(x-r*.55,y-wing-1),(x,y+2),(x+r*.55,y-wing-1),(x+r,y-wing)],"#29243e",3)
    # A small sailboat drifts in the sheltered inlet.
    x,y=565+46*sin(t),435+2*cos(3*t)
    d.polygon([(x-36,y),(x+33,y),(x+23,y+7),(x-23,y+7)],"#171e34")
    d.polygon([(x-3,y-81),(x-3,y-4),(x-34,y-4)],"#ffe0a0")
    d.polygon([(x+1,y-61),(x+25,y-5),(x+1,y-5)],"#e99071")
    d.line((x-1,y-85,x-1,y),"#27243b",2)
    pixels=np.asarray(pic)
    shifts=6*np.sin(water*.45+2*t)+4*np.cos(water*1.75-t)
    rows=(LAKE-1-water*1.22+shifts).clip(0,LAKE-1).astype(int)
    cols=(np.arange(W)[None,:]+(shifts*1.6).astype(int)[:,None]).clip(0,W-1)
    waves=pixels[rows[:,None],cols]*.77+[19,7,29]
    pic.paste(Image.fromarray(waves.astype("uint8")),(0,LAKE))
    d=ImageDraw.Draw(pic,"RGBA")
    for i in range(115):
        y=LAKE+(i*71)%274
        x=373+sin(i*7.17+t)*((y-LAKE)*.48+11)
        w=16+14*cos(i*31+2*t)
        d.line((x-w,y,x+w,y),(255,218,141,int(125+95*sin(t*3+i))),2)
    pic.paste(front,mask=front)
    clip.stdin.write(pic.tobytes())
clip.stdin.close()
if clip.wait(): raise SystemExit("ffmpeg failed")
