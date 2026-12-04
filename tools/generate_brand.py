"""Original procedural ExpertPvP emblem. No reference image is read or embedded.

128-unit pixel geometry -> SVG, PNG metadata icon and the Java GUI triangle mesh.
The supplied avatar was used only as a visual composition reference.
"""
import json
import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT=Path(__file__).resolve().parents[1]
ASSETS=ROOT/'src/main/resources/assets/expertpvp'
SHAPES=[]

def poly(points,color,glow=0,alpha=255):
    SHAPES.append({'points':[[round(float(x),3),round(float(y),3)] for x,y in points],'color':color,'glow':glow,'alpha':alpha})
def rect(x,y,w,h,color,glow=0):poly([(x,y),(x+w,y),(x+w,y+h),(x,y+h)],color,glow)
def bloom(x,y,rx,ry,color,strength=22):
    # Nested translucent geometry: the same light is available to the live GUI mesh.
    for ring in range(14,0,-1):
        r=ring/14
        points=[(x+math.cos(i*math.tau/24)*rx*r,y+math.sin(i*math.tau/24)*ry*r) for i in range(24)]
        poly(points,color,alpha=round(strength*(1-r*.72)))
def lerp(a,b,t):
    return '#'+''.join(f'{round(int(a[i:i+2],16)*(1-t)+int(b[i:i+2],16)*t):02x}' for i in (1,3,5))
def outline(points,color,width):
    # Pixel-stepped silhouette, expanded as overlapping axis-aligned rim segments.
    for a,b in zip(points,points[1:]+points[:1]):
        x0,y0=a;x1,y1=b
        if abs(x1-x0)<.01:rect(x0-width/2,min(y0,y1)-width/2,width,abs(y1-y0)+width,color)
        elif abs(y1-y0)<.01:rect(min(x0,x1)-width/2,y0-width/2,abs(x1-x0)+width,width,color)
        else:
            dx,dy=x1-x0,y1-y0;length=math.hypot(dx,dy);nx,ny=-dy/length*width/2,dx/length*width/2
            poly([(x0+nx,y0+ny),(x1+nx,y1+ny),(x1-nx,y1-ny),(x0-nx,y0-ny)],color)

def geometry():
    shield=[(34,16),(82,16),(82,20),(90,20),(90,25),(99,25),(99,31),(106,31),(106,67),
        (103,67),(103,75),(100,75),(100,82),(97,82),(97,88),(93,88),(93,94),(89,94),
        (89,99),(84,99),(84,104),(79,104),(79,108),(74,108),(74,112),(69,112),(69,115),
        (63,115),(63,112),(58,112),(58,108),(54,108),(54,104),(49,104),(49,100),(45,100),
        (45,95),(40,95),(40,89),(35,89),(35,84),(31,84),(31,78),(27,78),(27,71),
        (24,71),(24,65),(20,65),(20,35),(24,35),(24,29),(30,29),(30,23),(34,23)]
    # Deep stepped shield and a restrained, broad purple halo.
    rect(44.5,11,42,5.5,'#5A08AA',1.1)
    poly(shield,'#400578',4.2)
    outline(shield,'#5707A3',7)
    poly(shield,'#14062F')
    # Interior bevels: intentionally fewer facets than the reference for small-size legibility.
    poly([(27,40),(32,40),(32,35),(38,35),(38,30),(43,30),(43,25),(82,25),(82,30),(87,30),(87,35),(94,35),(94,69),(90,69),(90,80),(83,80),(83,91),(74,91),(74,102),(63,102),(63,96),(53,96),(53,85),(44,85),(44,73),(36,73),(36,61),(27,61)],'#25104A')
    rect(38,30,5,47,'#481784');rect(32,40,6,37,'#30115F')
    rect(43,25,39,4.6,'#7012CE');rect(50.6,29.6,8,55,'#501093')
    rect(58.6,29.6,8,63,'#6B09C2',2.2);rect(66.6,29.6,8,60,'#42107C')
    rect(74.6,29.6,8,61,'#2B0A5F');rect(82.6,35,6,47,'#23094D')
    bloom(61.8,59.5,15,30,'#9A00FF',11)
    # A white-pink upper rim and violet lower rim, pixel-aligned all around.
    path=shield
    for i,(a,b) in enumerate(zip(path,path[1:]+path[:1])):
        y=(a[1]+b[1])/2
        if i==0:continue
        if a[0]<=35 and y<40:c='#F9DCFF'
        elif a[0]<=25:c=lerp('#F6BCFF','#BB43F3',min(1,max(0,(y-34)/48)))
        elif y>92:c=lerp('#A34BEE','#EF9EFF',min(1,(y-92)/23))
        else:c=lerp('#8D36DE','#CE72F8',min(1,max(0,(y-35)/55)))
        outline([a,b],c,3.9)
    for i in range(10):rect(34+i*4.8,16,4.8,4.6,lerp('#FFF4FF','#A465ED',i/9))
    # Clear upper-left stair highlights.
    rect(28,21.5,6,4.6,'#F1C5FF');rect(24,27,6,4.6,'#FFF6FF');rect(20,33,4.6,6,'#F9E9FF')
    # The two orbit fragments and white sparkles behind the sword.
    for i,(x,y,w,h) in enumerate([(36.7,55,1.4,4),(37.8,52.6,1.5,3),(39,50.4,1.7,2.6),(40.8,48.7,2.2,2),(43,47,2.6,2),(45.6,45.7,3.4,1.8),(49,45.1,3.7,1.4)]):
        rect(x,y,w,h,lerp('#A747F0','#F6A8FF',i/6),1.3)
    for i,(x,y,w,h) in enumerate([(70,87,4,1.5),(74,86.4,3,1.6),(77,85,3,1.7),(80,83.4,2.5,2),(82.5,81.4,2.1,2),(84,79,1.7,3),(85.4,75.5,1.3,4)]):
        rect(x,y,w,h,lerp('#AC4AEF','#FFD5FF',i/6),1.3)
    star=[(63,23.5),(64,33.8),(65.2,33.8),(65.2,36.1),(68,36.1),(68,37.8),(73.5,38.4),(75.3,39.2),
        (73.5,39.9),(68,40.4),(68,42.2),(65.2,42.2),(65.2,44.6),(64,44.6),(63.3,52.6),
        (62.6,54),(61.8,44.6),(60.5,44.6),(60.5,42.2),(58.1,42.2),(58.1,40.4),(52.8,39.9),
        (50.3,39.2),(52.8,38.4),(58.1,37.8),(58.1,36.1),(60.5,36.1),(60.5,33.8),(61.8,33.8)]
    bloom(63,39.2,13,14,'#CB27FF',30)
    poly([(63+(x-63)*1.11,39.2+(y-39.2)*1.11) for x,y in star],'#E970FF',3.3)
    poly(star,'#FFF5FF')
    for x,y in [(31.9,58.3),(92.0,72.0)]:
        bloom(x,y,5.5,5.5,'#BC24FF',23)
        rect(x-3.1,y-.85,6.2,1.7,'#FDF1FF',2);rect(x-.85,y-3.2,1.7,6.4,'#FDF1FF',2)
    # Diagonal sword shadow separates the blade from the shield interior.
    blade=[(52,66),(57.2,66),(57.2,60.8),(62.4,60.8),(62.4,55.6),(67.6,55.6),(67.6,50.4),
        (72.8,50.4),(72.8,45.2),(78,45.2),(78,40),(83.2,40),(83.2,34.8),(88.4,34.8),
        (88.4,30),(104.4,29),(104.4,46.8),(99.2,46.8),(99.2,52),(94,52),(94,57.2),
        (88.8,57.2),(88.8,62.4),(83.6,62.4),(83.6,67.6),(78.4,67.6),(78.4,72.8),
        (73.2,72.8),(73.2,78),(68,78),(68,82),(58,82),(47,72),(52,72)]
    poly([(x+3,y+4) for x,y in blade],'#08031A')
    poly(blade,'#189BE5',1.2);outline(blade,'#C69CFF',1.5);poly(blade,'#0751AA')
    # Hand-authored diamond facets, not traced pixels from the image.
    palettes=[('#1687DB','#DFFBFF','#67E9F6','#064698'),('#1F98E5','#F3FFFF','#82F1F6','#0752B3')]
    for row in range(9):
        y=30+row*5.2;x=88.4-max(0,row)*5.2
        count=3 if row==0 else 4
        for col in range(count):
            c=palettes[row%2][col];xx=x+col*5.2
            rect(xx,y,5.2,5.2,c)
            if col==2 or col==1 and row%2:poly([(xx,y+5.2),(xx+5.2,y),(xx+5.2,y+5.2)],'#3BCBEA' if col==2 else '#94E8F4')
    # Polished arrow tip with a cyan reflected face.
    poly([(93.6,30),(104.0,29.6),(104.0,40.4)],'#0360B6')
    poly([(93.6,30),(104.0,29.6),(98.8,35.2)],'#0D9FE4')
    # Grip, drawn before the crossguard.
    root=(44,86.8);u=(-math.sqrt(.5),math.sqrt(.5));v=(math.sqrt(.5),math.sqrt(.5))
    def point(t,s):return(root[0]+u[0]*t+v[0]*s,root[1]+u[1]*t+v[1]*s)
    poly([point(-1,-5),point(19,-5),point(19,5),point(-1,5)],'#17052F')
    for i in range(5):
        t=i*3.2;poly([point(t,-4),point(t+3.2,-4),point(t+3.2,4),point(t,4)],'#5C0BA4' if i%2 else '#8F1BD4')
        poly([point(t,-4),point(t+1.4,-4),point(t+1.4,2),point(t,2)],'#EAA8FF')
        poly([point(t,2),point(t+3.2,2),point(t+3.2,4),point(t,4)],'#320668')
    guard=[(35.4,64.2),(44.6,64.2),(44.6,68.2),(48.6,68.2),(48.6,72.2),(52.6,72.2),(52.6,76.2),
        (57,76.2),(57,81),(62,81),(62,86),(66.6,86),(66.6,95.6),(55,95.6),(55,90),
        (50.6,90),(50.6,85.6),(46.2,85.6),(46.2,81.2),(42,81.2),(42,77),(35.4,77)]
    poly([(x+1.7,y+2.4) for x,y in guard],'#0B031C');poly(guard,'#6513AD',1.3);outline(guard,'#DEA2F8',1.2)
    rect(36.1,65,8.1,10.4,'#8023C7');poly([(36.1,65),(44.2,65),(36.1,75.4)],'#B250E8')
    # Strong diagonal white/cyan guard highlight.
    for i in range(5):
        x=39.5+i*4.6;y=68.4+i*4.6
        rect(x,y,7.8,7.8,'#BCF6FF' if i%2==0 else '#61D8ED')
        poly([(x,y),(x+7.8,y+7.8),(x,y+7.8)],'#F5FFFF')
    rect(58.5,89.7,7.1,4.6,'#4DCDE9')
    # Gem pommel with the same cyan facets and a violet pixel frame.
    pommel=[(25.4,96.5),(28,96.5),(28,93.2),(36.2,93.2),(36.2,96.5),(39.2,96.5),(39.2,108),
        (36.8,108),(36.8,110),(25.4,110)]
    poly([(x+1.7,y+1.7) for x,y in pommel],'#09021A');poly(pommel,'#7220B4',1.1);outline(pommel,'#CA80F3',1.1)
    rect(28.1,97,7.5,9.1,'#12B6E1');poly([(28.1,97),(35.6,97),(28.1,106.1)],'#F0FFFF')
    poly([(31.9,101.4),(35.6,97),(35.6,106.1),(28.1,106.1)],'#36D7EF')
    rect(28.1,94,8.1,1.1,'#FDE6FF');rect(25.7,97,1.1,10.7,'#F6BCFF')

def triangulate(points):
    points=[tuple(p) for p in points]
    # Remove collinear vertices so stair geometry does not produce zero-area ears.
    changed=True
    while changed and len(points)>3:
        changed=False
        for i,p in enumerate(points):
            a=points[i-1];b=points[(i+1)%len(points)]
            if abs((p[0]-a[0])*(b[1]-p[1])-(p[1]-a[1])*(b[0]-p[0]))<1e-7:
                points.pop(i);changed=True;break
    area=sum(a[0]*b[1]-b[0]*a[1] for a,b in zip(points,points[1:]+points[:1]))
    if area<0:points.reverse()
    def cross(a,b,c):return(b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0])
    result=[]
    while len(points)>3:
        for i,b in enumerate(points):
            a=points[i-1];c=points[(i+1)%len(points)]
            if cross(a,b,c)<=1e-8:continue
            inside=any(cross(a,b,p)>1e-8 and cross(b,c,p)>1e-8 and cross(c,a,p)>1e-8 for j,p in enumerate(points) if j not in {(i-1)%len(points),i,(i+1)%len(points)})
            if not inside:
                result.append([a,b,c]);points.pop(i);break
        else:raise ValueError('Self-intersecting brand polygon')
    if len(points)==3:result.append(points)
    return result

def rgba(hexcolor,alpha=255):return tuple(int(hexcolor[i:i+2],16) for i in (1,3,5))+(alpha,)
def render(size,background):
    scale=size/128
    image=Image.new('RGBA',(size,size),(7,2,28,255) if background else (0,0,0,0))
    for shape in SHAPES:
        if shape['glow']:
            glow=Image.new('RGBA',image.size);draw=ImageDraw.Draw(glow)
            draw.polygon([(round(x*scale),round(y*scale)) for x,y in shape['points']],fill=rgba(shape['color'],130))
            image=Image.alpha_composite(image,glow.filter(ImageFilter.GaussianBlur(shape['glow']*scale)))
        layer=Image.new('RGBA',image.size);ImageDraw.Draw(layer).polygon([(round(x*scale),round(y*scale)) for x,y in shape['points']],fill=rgba(shape['color'],shape['alpha']))
        image=Image.alpha_composite(image,layer)
    return image

def main():
    geometry();(ASSETS/'brand').mkdir(parents=True,exist_ok=True)
    mesh=[]
    # Runtime halo geometry is deliberately light: wide low-alpha silhouettes below the actual mark.
    for shape in SHAPES:
        if shape['glow']>=2:
            points=shape['points'];cx=sum(x for x,y in points)/len(points);cy=sum(y for x,y in points)/len(points)
            for factor,alpha in [(1.11,8),(1.065,16),(1.025,28)]:
                expanded=[(cx+(x-cx)*factor,cy+(y-cy)*factor) for x,y in points]
                for tri in triangulate(expanded):mesh.append({'xy':[round(v,3) for p in tri for v in p],'argb':f'{alpha:02X}'+shape['color'][1:]})
        for tri in triangulate(shape['points']):mesh.append({'xy':[v for p in tri for v in p],'argb':f'{shape["alpha"]:02X}'+shape['color'][1:]})
    compact=[]
    compact_colors={'#400578','#5707A3','#14062F','#189BE5','#C69CFF','#0751AA','#DFFBFF','#F3FFFF','#67E9F6','#82F1F6','#E970FF','#17052F','#6513AD','#DEA2F8','#7220B4','#12B6E1'}
    for shape in SHAPES:
        if shape['color'] in compact_colors and shape['alpha']==255:
            for tri in triangulate(shape['points']):compact.append({'xy':[v for p in tri for v in p],'argb':'FF'+shape['color'][1:]})
    (ASSETS/'brand/mark.json').write_text(json.dumps({'size':128,'triangles':mesh,'compact':compact},separators=(',',':'))+'\n',encoding='utf-8')
    svg=['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">']
    svg+=['<polygon points="'+' '.join(f'{x},{y}' for x,y in s['points'])+'" fill="'+s['color']+'" opacity="'+str(round(s['alpha']/255,4))+'"/>' for s in SHAPES]
    svg.append('</svg>');(ASSETS/'brand/mark.svg').write_text('\n'.join(svg)+'\n',encoding='utf-8')
    render(256,True).save(ASSETS/'icon.png')
    (ROOT/'verification/brand').mkdir(parents=True,exist_ok=True)
    render(1024,True).save(ROOT/'verification/brand/expertpvp-emblem.png')
    render(1024,False).save(ROOT/'verification/brand/expertpvp-emblem-transparent.png')
    print(f'Generated {len(SHAPES)} vector shapes / {len(mesh)} triangles without reading the reference image')

if __name__=='__main__':main()
