import * as T from 'three'
import {RoundedBoxGeometry} from 'three/addons/geometries/RoundedBoxGeometry.js'
import level from './build/level.json'
const canvas=document.querySelector('canvas')!, c=canvas.getContext('2d')!, audio=document.querySelector('audio')!
const icon=new Image();icon.src='icon.png'
const {sin,cos,PI,abs,min,max}=Math
const ink='#201339',cream='#fff7da',red='#ff342c',yellow='#ffdc41',purple='#7234ed',mint='#48ebbf',skin='#c47851'
const gl=new T.WebGLRenderer({alpha:true,antialias:true,preserveDrawingBuffer:true})
// Keep stage coordinates fixed while rasterizing both layers at full HD.
canvas.width=1920;canvas.height=1080
c.scale(canvas.width/1280,canvas.height/720)
gl.setSize(canvas.width,canvas.height)
const scene=new T.Scene(), camera=new T.OrthographicCamera(0,1280,720,0,1,4000)
camera.position.z=2000
scene.add(new T.HemisphereLight(0xfffaff,0xffbbd5,1.77))
for(const [x,y,z,p] of [[-4,6,5,2.1],[4,4,-3,3]]){
 const l=new T.DirectionalLight(0xfff7ef,p);l.position.set(x,y,z);scene.add(l)
}
function group(parent:T.Object3D,x=0,y=0,z=0){
 const o=new T.Group();parent.add(o);o.position.set(x,y,z);return o
}
function mesh(g:T.Object3D,geom:T.BufferGeometry,col:string,x:number,y:number,z:number){
 const m=new T.Mesh(geom,new T.MeshPhongMaterial({color:col,shininess:38,specular:0x28222c}))
 m.position.set(x,y,z);g.add(m);return m
}
const sphere=new T.SphereGeometry(1,32,22)
function ball(g:T.Object3D,col:string,x:number,y:number,z:number,w:number,h=w,d=w){
 const o=mesh(g,sphere,col,x,y,z);o.scale.set(w,h,d);return o
}
function box(g:T.Object3D,col:string,x:number,y:number,z:number,w:number,h:number,d:number,r=12){
 return mesh(g,new RoundedBoxGeometry(w,h,d,4,r),col,x,y,z)
}
function hoop(g:T.Object3D,col:string,x:number,y:number,z:number,r:number,t:number){
 return mesh(g,new T.TorusGeometry(r,t,12,72),col,x,y,z)
}
// Radar clown, with articulated gaze and a spring-loaded nose
const clown=group(scene)
ball(clown,purple,0,0,0,141,141,64)
ball(clown,'#ba74ff',0,0,24,124,124,49)
hoop(clown,'#ecadff',0,0,61,83,3)
for(let i=-4;i<=4;i++){
 let a=i*.34
 ball(clown,'#dc1021',sin(a)*129,cos(a)*129,16,43)
 ball(clown,red,sin(a)*128,cos(a)*128+6,39,34)
 ball(clown,'#ff4537',sin(a)*123-8,cos(a)*121+11,58,18)
}
const pupils:T.Mesh[]=[]
for(const side of [-1,1]){
 ball(clown,'white',side*37,28,74,37,48,20)
 pupils.push(ball(clown,ink,side*33,24,92,15,24,9))
 ball(clown,'white',side*33-4,35,102,5)
}
const nose=ball(clown,'#ff1712',0,-13,102,37)
ball(clown,'#ffada0',-13,1,135,8,6,4)
for(let i=-18;i<=18;i++)ball(clown,ink,i*3,-76+i*i*.088,67-i*i*.014,5)
for(const s of [-1,1])ball(clown,yellow,28*s,-139,32,38,25,20).rotation.z=s*.3
ball(clown,red,0,-140,51,17)
// Michael
const man=group(scene),head=group(man,0,82,0),hair='#321925'
ball(man,skin,0,-29,0,45,43,41)
ball(man,'#ff8b20',0,-123,0,107,130,73)
hoop(man,'#e55b14',0,-33,0,52,15).rotation.x=1.36
ball(head,skin,0,0,0,103,112,83)
ball(head,hair,0,43,-35,115,98,78)
const eyes:T.Mesh[]=[],brows:T.Mesh[]=[],arms:T.Group[]=[],legs:T.Group[]=[],shoes:T.Group[]=[]
for(const s of [-1,1]){
 ball(head,skin,s*101,-6,0,22,29,18)
 ball(head,'#983c29',s*105,-6,15,10,15,6)
 ball(head,'white',s*39,0,74,28,33,12)
 eyes.push(ball(head,ink,s*39,0,86,10,17,5))
 hoop(head,ink,s*40,0,88,36,5)
 brows.push(ball(head,hair,s*41,46,74,25,6,6))
 const arm=group(man,s*85,-72,0);arms.push(arm)
 ball(arm,'#ff8b20',0,-62,0,35,92,38)
 ball(arm,skin,0,-143,0,30,36,32)
 const leg=group(man,s*44,-203,0);legs.push(leg)
 box(leg,ink,0,-61,0,69,150,68,31)
 const shoe=group(leg,0,-134,0);shoes.push(shoe)
 box(shoe,cream,0,0,17,78,47,114,21)
 box(shoe,red,0,-16,17,80,17,117,8)
}
box(head,ink,0,2,88,18,8,8)
ball(head,'#dd8056',0,-23,86,15,19,17)
const mouth=ball(head,'#511b2a',0,-59,73,21,5,6)
for(let i=-4;i<=4;i++)ball(head,hair,i*24,104-i*i*3,-4+cos(i)*40,36+7*cos(i))
const bag=group(man,-87,-114,59)
box(bag,'#058e8a',0,0,0,111,134,60,24)
box(bag,'#11bca2',0,-21,27,90,66,34,16)
hoop(bag,ink,0,63,0,23,7)
ball(bag,cream,0,-18,47,22,22,7)
ball(bag,red,0,-18,55,11,11,4)
const handset=group(arms[1],0,-154,22)
box(handset,ink,0,0,0,59,107,13,6)
ball(handset,purple,0,18,7,17,17,3)
// Studio product shot
const phone=group(scene)
box(phone,'#342853',0,0,0,323,578,45,22)
box(phone,'#110e21',0,0,16,318,573,29,14)
const screen=document.createElement('canvas');screen.width=600;screen.height=1080
const ctx=screen.getContext('2d')!,tex=new T.CanvasTexture(screen);tex.colorSpace=T.SRGBColorSpace
const panel=new T.Mesh(new T.PlaneGeometry(296,534),new T.MeshBasicMaterial({map:tex}))
phone.add(panel);panel.position.z=31
box(phone,ink,0,250,34,89,20,7)
box(phone,'#c79cee',162,62,0,6,77,12)
const server=group(scene)
for(let i=0;i<3;i++){
 box(server,'#42346f',0,i*88-88,0,355,84,184,18)
 box(server,ink,0,i*88-88,86,324,61,22)
 for(let j=0;j<3;j++)ball(server,j?mint:red,-128+j*28,i*88-88,99,9)
 for(let j=0;j<7;j++)box(server,'#7c69a7',30+j*16,i*88-88,98,7,30,5)
}
const clamp=(t:number)=>min(1,max(0,t))
function pop(t:number){return t<=0?0:1-exp(-8*t)*cos(13*t)}
const exp=Math.exp
function put(o:T.Group,x:number,y:number,s:number,a=0,b=0,r=0){
 o.visible=s>0;o.position.set(x,720-y,0);o.scale.setScalar(s);o.rotation.set(b,a,r)
}
function rect(x:number,y:number,w:number,h:number,r:number,color:string,k=c){
 k.fillStyle=color;k.beginPath();k.roundRect(x,y,w,h,r);k.fill()
}
function dot(x:number,y:number,r:number,color:string,k=c){rect(x-r,y-r,2*r,2*r,r,color,k)}
function title(s:string,x:number,y:number,size:number,color=ink,k=c,font='Pop'){
 k.font=size+'px '+font;k.textAlign='center';k.textBaseline='middle';k.fillStyle=color;k.fillText(s,x,y)
}
function punch(s:string,x:number,y:number,size:number,col=cream){
 title(s,x,y+7,size,ink);title(s,x,y,size,col)
}
function label(s:string,x:number,y:number,color=yellow,size=23){
 c.font=size+'px Sans';const w=c.measureText(s).width+1.9*size
 rect(x-w/2,y-size,w,2*size,size,color);title(s,x,y,size,ink,c,'Sans')
}
function rays(t:number,a:string,b:string,x=640,y=360){
 rect(0,0,1280,720,0,a)
 c.save();c.translate(x,y);c.rotate(t*.14);c.fillStyle=b
 for(let i=0;i<24;i++){c.rotate(PI/12);c.beginPath();c.moveTo(0,0);c.lineTo(1600,0);c.lineTo(1600,164);c.fill()}
 c.restore()
}
function park(t:number){
 const grad=c.createLinearGradient(0,0,0,560);grad.addColorStop(0,'#52d3ff');grad.addColorStop(1,'#fffacc');c.fillStyle=grad;c.fillRect(0,0,1280,720)
 dot(1070,132,88,yellow)
 for(let i=0;i<5;i++){
 let x=((i*370+t*14)%1700)-230,y=110+i%3*65
 for(let j=-1;j<2;j++)dot(x+j*52,y,54-abs(j)*16,'#fffdf2')
 }
 for(let i=0;i<20;i++){
 const x=(i*93+2000-36*t)%1750-200,h=120+76*sin(5*i)
 rect(x,478-h,89,h,6,'#89cace')
 for(let j=0;j<3;j++)rect(x+14+j*23,500-h,13,21,3,'#cef4de')
 }
 rect(0,455,1280,270,0,'#98df58')
 for(let i=0;i<12;i++){
 let x=(i*177+4200-t*175)%2100-300,y=380+45*sin(i*7)
 rect(x-12,y,24,550-y,10,'#93543b');dot(x,y,82,'#1da580');dot(x-19,y-22,60,'#4fc668')
 }
 rect(0,578,1280,112,0,'#ffcf92')
 for(let i=0;i<48;i++)dot((i*137+4200-t*245)%2100-200,530+i%5*10,5,i%2?cream:yellow)
}
function display(t:number){
 const k=ctx
 rect(0,0,600,1080,0,cream,k)
 title('9:41',77,41,26,ink,k,'Sans');title('5G   98%',508,41,25,ink,k,'Sans')
 k.drawImage(icon,44,106,92,92);title('AerGert',285,157,72,ink,k)
 if(t<10){
 k.drawImage(icon,62,256,476,476);title('You’re safe!',300,830,67,purple,k);title('Trust us.',300,915,42,ink,k,'Sans')
 }else if(t<16.5){
 title('Screen time',300,297,70,ink,k)
 for(let i=0;i<7;i++){
 const h=(81+i*33+80*sin(i*3)) * clamp((t-14)*2-i*.09)
 rect(56+i*72,713-h,51,h,13,i===6?red:purple,k)
 }
 title('Instagram',300,826,53,ink,k);title('6 h 42 min',300,931,83,red,k)
 }else if(t<35){
 title('Nearby trackers',300,284,57,ink,k)
 const fake=t>32.52
 for(let i=0;i<3;i++){
 const y=380+i*182
 rect(35,y,530,151,35,'#ebdfed',k);dot(113,y+76,44,fake?red:mint,k)
 title(fake?'!':'✓',113,y+76,48,ink,k)
 title(fake?['The moon','Your shadow','A ghost'][i]:['Backpack','Bicycle','Keys'][i],346,y+76,47,ink,k)
 }
 title(fake?'3 THREATS':'ALL CLEAR',300,997,44,fake?red:purple,k)
 }else{
 title('Michael',300,300,88,ink,k)
 dot(300,521,146,purple,k);dot(300,521,107,'#ac78ff',k);dot(300,521,58,cream,k);dot(300,521,24,red,k)
 title('Online • 6 h 42 min',300,754,42,ink,k,'Sans')
 rect(48,849,504,128,64,t>39.4?mint:yellow,k);title(t>39.4?'Sent!':'Send message',300,914,51,ink,k)
 }
 rect(200,1040,200,11,6,ink,k);tex.needsUpdate=true
}
function draw(t:number){
 for(const g of [man,clown,phone,server])g.visible=false
 handset.rotation.x=0;handset.position.set(0,-154,22)
 const walk=t<4.5, talk=(t>=23&&t<26.5)||(t>=47&&t<49.5)
 head.rotation.y=walk?.4-.84*clamp(t-2.7):.17*sin(5*t)+(t>=46?-.6*sin((t-46)*3):0)
 head.rotation.z=.05*sin(t*4)
 mouth.scale.y=talk?5+21*(level[Math.floor(24*t)]||0):t<3?4:12
 mouth.scale.x=talk?22:12
 for(let i=0;i<2;i++){
 const s=i*2-1
 // Match the planted foot to the foreground trees, lifting only on the return.
 const phase=(8*t/PI+i)%2
 const stride=197*PI/(16*sin(.45))
 const forward=walk?stride*(phase<1?1-2*phase:-cos(PI*(phase-1))):0
 const lift=walk&&phase>1?34*sin(PI*phase)**2:0
 const reach=134+8*cos(8*t)**2-lift
 const angle=-Math.atan2(forward,reach)
 legs[i].rotation.x=angle
 legs[i].children[0].scale.y=Math.hypot(reach,forward)/134
 shoes[i].position.y=-Math.hypot(reach,forward)
 shoes[i].rotation.x=-angle+.004*lift
 arms[i].rotation.x=walk?-s*.65*cos(8*t):i?-1.98+.09*sin(t*5):-.2
 arms[i].rotation.z=walk?s*.14:s*(i?.54:.24)
 eyes[i].scale.y=abs(sin(t*1.7+.3))<.085?2:16
 eyes[i].position.x=s*39+8*sin(t*4)
 brows[i].rotation.z=-s*(walk?.08:.32)
 pupils[i].position.x=s*33+9*sin(4*t)
 }
 nose.scale.setScalar(37+abs(sin(t*7))*3+(t>55.8&&t<56.5?14*abs(sin(19*t)):0))
 const bob=sin(4*t)*10
 if(walk){
 park(t);rect(619+22*t,621,285,29,15,'#70382c44')
 put(man,750+22*t,276-8*cos(8*t)**2,1,.45)
 if(t>2.2)put(clown,1110,345-177*pop(t-2.2)+bob,.68,-.46,0,.24)
 }else if(t<8.83){
 rays(t,purple,'#843ffc',922,335)
 put(phone,929,363+bob,.95*pop(t-4.5),-.24+.21*sin(t*2),0,-.09)
 punch('AerGert',385,318,150)
 if(t>7.38)punch('Now you do.',385,462,77,yellow)
 else label('PERSONAL TRACKER PROTECTION',385,449)
 }else if(t<10){
 rays(t,red,'#e61c2e',884,366)
 put(clown,892,363+bob,1.68*pop(t-8.83),.18*sin(6*t),0,.1)
 if(t>=8.92)punch('It’s us.',318,350,148)
 }else if(t<14){
 rect(0,0,1280,720,0,ink)
 for(let j=0;j<7;j++){
 c.strokeStyle='#594582';c.lineWidth=3;c.beginPath();c.arc(866,360,(t*78+j*78)%546,0,PI*2);c.stroke()
 }
 c.save();c.translate(866,360);c.rotate(t*2);c.fillStyle='#4cfbc341';c.beginPath();c.moveTo(0,0);c.arc(0,0,600,-.8,0);c.fill();c.restore()
 dot(866,360,41,cream);dot(866,360,31,red)
 if(t>11.45)for(let i=0;i<12;i++){
 let x=866+cos(i*2.4)*(164+10*i),y=360+sin(i*2.4)*(150+i*12)
 dot(x,y,19*pop(t-11.45-i*.12),mint)
 }
 label('LOCATION HISTORY',289,213,mint)
 punch(t<11.45?'You.':'Everyone',289,341,100)
 if(t>=11.45)punch('near you.',289,443,94,yellow)
 }else if(t<16.5){
 rays(t,'#ffb229',yellow,350,360)
 put(phone,348,360+bob,.96*pop(t-14),.29*sin(3*t),0,.08)
 title('Just five',890,290,111);title('more minutes.',890,407,88)
 }else if(t<23){
 rays(t,'#5423b7',purple,904,458)
 put(server,902,482,1.26,.36*sin(2*t),.29)
 put(clown,900,197+bob,.83,.3*sin(3*t))
 for(let i=0;i<8;i++){
 const f=(t*.61+i/8)%1
 dot(560+f*147,222+238*f+sin(f*7)*38,11,mint)
 }
 punch('Your data.',300,292,96)
 if(t>17.72)punch('Our server.',300,394,92,yellow)
 if(t>19.6)label('YOU’RE WELCOME.',300,519,mint)
 }else if(t<26.5||t>=43&&t<49.5){
 park(2)
 const close=t>=47
 arms[1].rotation.z=-.08;arms[1].rotation.x=(close?-1.21:-1.42)+.1*sin(t*5)
 handset.rotation.x=1.35
 handset.position.y=-169
 handset.position.z=58
 put(man,close?650:299,close?551:465+bob*.3,close?2.30:1.75,close?0:.19)
 if(t<26.5){
 rect(600,164,613,500,54,cream);label('MICHAEL   /   CUSTOMER',906,216)
 title('“What if',906,329,88);title('someone puts',906,416,84);title('a tracker in',906,502,84);title('my bag?”',906,588,84)
 }
 }else if(t<28.48){
 rays(t,red,'#ff5a29')
 put(clown,309,373,1.47*pop(t-26.5),.2,0,-.21)
 punch('GREAT',884,275,132);punch('QUESTION!',884,412,120,yellow)
 }else if(t<35){
 rays(t,'#38d5c1',mint,947,355)
 put(phone,928,360+bob,.97*pop(t-28.48),-.24*sin(t*3),0,-.06)
 title('Cloud-Powered',367,265,87);title('Reality™',367,383,124)
 if(t>32.52)label('NOW WITH IMAGINARY THREATS!',367,511)
 }else if(t<43){
 rays(t,'#5027af',purple,335,360)
 put(phone,322,360+bob,.97,.18*sin(2*t),0,.065)
 put(clown,891,256+bob,1.16*pop(t-35),-.32+.2*sin(t*3))
 punch(t<39?'Your dedicated':'Personal messages',892,522,t<39?76:65)
 punch(t<39?'stranger.':t<41?'on demand.':t<42?'Anytime.':'Anywhere.',892,608,88,yellow)
 }else{
 rays(t,purple,'#873af1',640,270)
 for(let i=0;i<90;i++){
 c.save();c.translate((i*317+sin(t+i)*52)%1280,(i*183+t*(80+i%5*30))%760-20);c.rotate(i+t*3)
 rect(-5,-10,10,20,2,[mint,yellow,red,cream][i%4]);c.restore()
 }
 put(clown,640,211+bob,.96*pop(t-49.5),.24*sin(4*t),0,.09*sin(t*3))
 punch('AerGert',640,446,143)
 if(t<56.5){
 const a=t<53.5?'We detect trackers.':'We are one.'
 if(t>50.5)punch(a,640,566,63)
 if((t>=52.2&&t<53.5)||t>=54.7)label(t<53.5?'SOMETIMES.':'ALWAYS.',640,646,yellow,36)
 }else{
 rect(0,550,1280,170,0,ink)
 title(t<57.82?'Tracker detection not guaranteed.':t<58.9?'Privacy sold separately.':t<61.2?'Side effects may include paranoia,':'and a significantly more informed',640,609,40,cream,c,'Sans')
 title(t<58.9?'Terms and conditions apply to you.':t<61.2?'unexplained notifications,':'system administrator.',640,665,38,yellow,c,'Sans')
 }
 }
 if(phone.visible)display(t)
 gl.render(scene,camera);c.drawImage(gl.domElement,0,0,1280,720)
 if(t<4.5){
 rect(54,184,488,204,42,cream)
 title('Who’s',298,247,83);title('watching?',298,330,86)
 }
 if(t>=43&&t<47){
 c.save();c.translate(897,345-525*(1-pop(t-43)))
 rect(-323,-133,646,286,42,'#210f4050');rect(-323,-148,646,286,42,cream)
 c.drawImage(icon,-278,-121,73,73)
 title('AerGert',-93,-82,46);title('now',240,-82,27,ink,c,'Sans')
 title('That’s enough Instagram',0,2,47,ink,c,'Sans');title('for today, Michael.',0,68,49,ink,c,'Sans')
 c.restore()
 }
 if(t>=47&&t<49.5)label('“HOW DO YOU KNOW MY NAME?”',640,638,yellow,32)
 if(t>63.75){c.globalAlpha=clamp((t-63.75)*4);rect(0,0,1280,720,0,ink);c.globalAlpha=1}
}
Promise.all([icon.decode(),document.fonts.load('80px Pop'),document.fonts.load('25px Sans')]).then(()=>{
 draw(0)
 Object.assign(window,{frame:(t:number)=>{draw(t);return canvas.toDataURL('image/jpeg',.957).split(',')[1]}})
 const toggle=()=>audio.paused?audio.play():audio.pause()
 canvas.onclick=toggle
 document.onkeydown=e=>{if(e.code==='Space'){e.preventDefault();toggle()}}
 function play(){draw(audio.currentTime);if(!audio.paused)requestAnimationFrame(play)}
 audio.onplay=()=>{audio.removeAttribute('paused');play()}
 audio.onpause=()=>audio.setAttribute('paused','')
 audio.onseeked=()=>draw(audio.currentTime)
 audio.onended=()=>draw(0)
})
