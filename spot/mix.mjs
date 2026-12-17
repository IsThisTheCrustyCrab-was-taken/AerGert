import {execFileSync as run} from 'node:child_process'
import {writeFileSync} from 'node:fs'
const rate=44100, out=new Float32Array(64*rate), level=[]
const {sin,PI,exp}=Math
function sound(start,dur,fn){
 const off=Math.round(start*rate)
 for(let j=0;j<dur*rate && off+j<out.length;j++){
  const t=j/rate
  out[off+j]+=fn(t,j)*Math.min(1,t*250,(dur-t)*65)
 }
}
// Karolina saying /ˈɛʁɡɐt/. Use isolated reads, preserving the original English timing.
const pickup=run('ffmpeg',['-v','error','-i','audio/aergert-de.mp3','-ar','44100','-ac','1','-f','f32le','-'])
const german=new Float32Array(pickup.buffer,pickup.byteOffset,pickup.length/4)
const sample=t=>Math.round(t*rate)
const energy=clip=>clip.reduce((sum,x)=>sum+x*x,0)
function replaceName(data,start,end,from,to){
 const old=data.subarray(sample(start),sample(end))
 const word=german.subarray(sample(from),sample(to))
 if(word.length>old.length)throw Error('Name exceeds dialogue gap')
 const gain=Math.sqrt(energy(old)/energy(word))
 console.log('Pickup gain',gain,'peak',Math.max(...word.map(Math.abs))*gain)
 old.fill(0)
 for(let j=0;j<word.length;j++)old[j]=word[j]*gain*Math.min(1,j/440,(word.length-1-j)/440)
}
const starts=[.4,10,23,26.5,35,43.5,47,49.5,56.5]
for(const [i,s] of starts.entries()){
 const buf=run('ffmpeg',['-v','error','-i','audio/'+i+'.mp3','-af','atempo='+(i===8?1.39:1)+',loudnorm=I=-16:TP=-2:LRA=8','-ar','44100','-ac','1','-f','f32le','-'],{maxBuffer:8000000})
 const data=new Float32Array(buf.buffer,buf.byteOffset,buf.length/4)
 if(i===0)replaceName(data,5.664,6.85,.098,.966)
 if(i===7)replaceName(data,.065,1.005,3.74,4.59)
 console.log(i,data.length/rate)
 sound(s,data.length/rate,(_,j)=>data[j])
}
for(let i=0;i<64*24;i++){
 let sum=0
 for(let j=0;j<1837;j++)sum+=out[Math.floor(i*rate/24)+j]**2
 level.push(Math.min(1,Math.sqrt(sum/1837)*6))
}
writeFileSync('build/level.json',JSON.stringify(level))
function note(s,n,d,v,k=0){
 const f=440*2**((n-69)/12)*2*PI
 sound(s,d,t=>v*exp(-(k===1?2:5)*t)*(sin(t*f+.008*sin(32*t))+.34*sin(2*t*f)+.17*sin(3*t*f)+.09*sin(4*t*f)))
}
// Plucked swing quartet, then a double-time calliope tag
for(const [start,end,beat] of [[0,8.35,.48],[10,22.7,.45],[26.5,42.85,.46],[49.5,55.8,.4],[56.5,63.1,.29]]){
 for(let b=0;start+b*beat<end;b++){
 const s=start+b*beat, c=[[48,64,67,71,74],[45,60,64,67,72],[41,60,65,69,72],[43,59,62,65,69]][Math.floor(b/4)%4]
 note(s,c[0]+(b%4===2?7:0),beat,.063,1)
 for(const n of c.slice(1))note(s+beat*.51,n,beat*.42,.019)
 const m=c[1+[2,1,3,2,1,0,1,2,3,2,1,0,1,2,1,0][b%16]]+12
 if(b%4!==3||start>56)note(s,m,.31,.024)
 if(b%4===1)note(s+beat*.68,m-2,.2,.018)
 sound(s,.14,t=>.065*sin(360*t+6*(1-exp(-42*t)))*exp(-23*t))
 let seed=127
 sound(s+beat*.52,.085,t=>.036*exp(-40*t)*((seed=seed*16807%2147483647)/1073741824-1))
 }
}
for(const s of [4.6,10,11.7,14,16.55,28.55,32.6,39.4,43,52.2,54.7]){
 note(s,83,.36,.065);note(s+.115,90,.5,.049)
}
for(const s of [8.36,26.32,34.8,49.3])sound(s,.23,t=>.074*sin(1250*t+8000*t*t)*sin(13*t))
for(const s of [43,43.19])sound(s,.14,t=>.105*sin(835*t+.5*sin(1550*t)))
for(const [s,f,d] of [[9.52,365,.22],[55.83,440,.17],[56.03,320,.34],[63.3,270,.43]]){
 sound(s,d,t=>.123*Math.tanh(2*(sin(f*6.28*t+2*sin(31*t))+.72*sin(f*7.7*t)))*Math.min(1,(d-t)*12))
}
for(const n of [48,60,64,67,72])note(63.13,n,.8,.046,1)
writeFileSync('build/mix.raw',Buffer.from(out.buffer))
run('ffmpeg',['-y','-loglevel','error','-f','f32le','-ar','44100','-ac','1','-i','build/mix.raw','-af','alimiter=limit=0.93:level=false','-b:a','192k','build/mix.mp3'])
