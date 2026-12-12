# V32: erzeugt app/src/test/resources/V32_Test.djvu (3 Seiten: Text, Foto, Text; Textebene; Inhaltsverzeichnis).
# Benötigt Pillow und die DjVuLibre-Werkzeuge cjb2, c44, djvm, djvused (aus djvulibre-3.5.30.1/tools mit app/src/main/cpp gebaut):
#   python3 djvu_fixture.py && cjb2 -dpi 300 p1.pbm p1.djvu && cjb2 -dpi 300 p3.pbm p3.djvu && c44 -dpi 75 p2.ppm p2.djvu
#   djvm -c V32_Test.djvu p1.djvu p2.djvu p3.djvu
#   djvused V32_Test.djvu -e 'select 1; set-txt p1.txt; select 3; set-txt p3.txt; set-outline outline.txt' -s
from PIL import Image, ImageDraw, ImageFont
import json, sys
W,H,DPI=1240,1754,300
font=ImageFont.truetype('../app/src/main/assets/fonts/LiberationSans-Regular.ttf', 54)
big=ImageFont.truetype('../app/src/main/assets/fonts/LiberationSans-Bold.ttf', 80)
def page(lines, name):
    im=Image.new('1',(W,H),1); d=ImageDraw.Draw(im)
    y=150; zones=[]
    for li,(txt,f) in enumerate(lines):
        x=120; words=[]
        for w in txt.split(' '):
            l,t,r,b=d.textbbox((x,y),w,font=f)
            d.text((x,y),w,font=f,fill=0)
            words.append((l,H-b,r,H-t,w))
            x=r+f.size*0.3
        zones.append(words)
        y+=int(f.size*1.6)
    im.save(name+'.pbm')
    def q(s): return '"'+s.replace('\\','\\\\').replace('"','\\"')+'"'
    out='(page 0 0 %d %d\n'%(W,H)
    for words in zones:
        x0=min(w[0] for w in words); y0=min(w[1] for w in words); x1=max(w[2] for w in words); y1=max(w[3] for w in words)
        out+=' (line %d %d %d %d\n'%(x0,y0,x1,y1)
        for (a,b,c,e,s) in words: out+='  (word %d %d %d %d %s)\n'%(a,b,c,e,q(s))
        out+=' )\n'
    out+=')\n'
    open(name+'.txt','w',encoding='utf-8').write(out)
page([('Chapitre premier',big),("L'information a été relayée",font),('par la presse régionale.',font),('Les rivières débordent «souvent».',font)],'p1')
page([('Chapitre deux',big),('Les attributions du ministre',font),('ont changé depuis lundi.',font)],'p3')
# Fotoseite (Farbe)
im=Image.new('RGB',(620,877),(240,240,235)); d=ImageDraw.Draw(im)
for i in range(0,620,4): d.line([(i,0),(i,877)],fill=(30+i//5,90,200-i//4))
d.ellipse((150,250,470,570),fill=(220,40,40)); d.rectangle((60,650,560,800),fill=(250,210,0))
im.save('p2.ppm')
open('outline.txt','w').write('(bookmarks ("Kapitel 1" "#1" ("Abschnitt 1.1" "#2")) ("Kapitel 2" "#3"))\n')
