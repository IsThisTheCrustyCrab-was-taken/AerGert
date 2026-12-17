import {chromium} from 'playwright-core'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {writeFileSync} from 'node:fs'
import {build} from 'esbuild'
await build({entryPoints:['show.ts'],bundle:true,outfile:'build/show.js'})
const browser=await chromium.launch({executablePath:process.env.CHROME,args:['--enable-unsafe-swiftshader','--allow-file-access-from-files']})
try{
 const page=await browser.newPage()
 page.on('pageerror',console.error)
 page.on('console',m=>{if(m.type()==='error')console.log(m.text())})
 await page.goto(new URL('index.html?render',import.meta.url).href)
 await page.waitForFunction(()=>window.frame)
 const exportFrame=async t=>Buffer.from(await page.evaluate(t=>window.frame(t),t),'base64')
 if(process.argv.length>2){
 for(const t of process.argv.slice(2))writeFileSync('build/'+t+'.jpg',await exportFrame(+t))
 }else{
 const ff=spawn('ffmpeg','-loglevel error -y -f image2pipe -framerate 24 -vcodec mjpeg -i - -i build/mix.mp3 -c:v libx264 -preset fast -crf 16 -pix_fmt yuv420p -c:a aac -b:a 192k -movflags +faststart -t 64 AerGert-1080p.mp4'.split(' '),{stdio:['pipe','inherit','inherit']})
 const done=once(ff,'exit')
 for(let i=0;i<1536;i++){
 if(!ff.stdin.write(await exportFrame(i/24)))await once(ff.stdin,'drain')
 if(!(i%120))console.log(i/24,'s')
 }
 ff.stdin.end()
 if((await done)[0])throw Error('encoding failed')
 }
}finally{await browser.close()}
