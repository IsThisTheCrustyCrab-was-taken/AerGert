import {readFileSync,writeFileSync} from 'node:fs'
const lines=readFileSync('captions.txt','utf8').trim().split('\n').map(l=>[parseFloat(l),l.slice(l.indexOf(' ')+1)])
const stamp=t=>new Date(Math.round(t*1000)).toISOString().slice(11,23).replace('.',',')
writeFileSync('AerGert-1080p.srt',lines.map(([t,l],i)=>[i+1,stamp(t)+' --> '+stamp(lines[i+1]?.[0]??64),l,''].join('\n')).join('\n'))
