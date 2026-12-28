'use strict';
const $ = id => document.getElementById(id);
const iconPaths = {
 panel:'M3 4h18v16H3z M9 4v16',plus:'M5 12h14M12 5v14',search:'M17 17l4 4M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0',
 settings:'M10 3h4l1 2 3 1 2 3-1 3 1 3-2 3-3 1-1 2h-4l-1-2-3-1-2-3 1-3-1-3 2-3 3-1z M15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
 down:'M6 9l6 6 6-6',more:'M5 12h.1M12 12h.1M19 12h.1',
 image:'M3 4h18v16H3z M3 17l5-5 4 4 4-5 5 6 M10 8a1 1 0 1 1-2 0 1 1 0 1 1 2 0',
 sliders:'M3 7h3m4 0h11M3 17h11m4 0h3M10 7a2 2 0 1 1-4 0 2 2 0 1 1 4 0M18 17a2 2 0 1 1-4 0 2 2 0 1 1 4 0',
 stop:'M6 6h12v12H6z',up:'M12 20V4M5 11l7-7 7 7',pen:'M4 16L16 4l4 4L8 20l-5 1zM13 7l4 4',
 code:'M7 6l-6 6 6 6M17 6l6 6-6 6M14 4l-4 16',list:'M8 6h13M8 12h13M8 18h13M3 6h.1M3 12h.1M3 18h.1',
 x:'M6 6l12 12M6 18L18 6',refresh:'M20 11a8 8 0 1 0-1 6M20 4v7h-7',
 copy:'M9 9h11v12H9zM5 16H4V3h11v2',download:'M12 3v12M6 10l6 6 6-6M4 18v3h16v-3',
 trash:'M3 6h18M9 6V3h6v3M6 6l1 15h10l1-15M10 10v7M14 10v7',check:'M4 12l5 5L20 6'
};
function icon(name) {
 const ns='http://www.w3.org/2000/svg';
 const svg=document.createElementNS(ns,'svg'),path=document.createElementNS(ns,'path');
 svg.setAttribute('viewBox','0 0 24 24');
 svg.setAttribute('aria-hidden','true');
 path.setAttribute('d',iconPaths[name]);
 if(name==='stop')path.setAttribute('fill','currentColor');
 if(name==='more')path.setAttribute('stroke-width',3.5);
 svg.append(path);
 return svg;
}
document.querySelectorAll('[data-icon]').forEach(el=>{
 el.prepend(icon(el.dataset.icon));
 if(el.ariaLabel) el.title=el.ariaLabel;
});
function node(tag,cls='',text=''){
 const el=document.createElement(tag);
 el.className=cls;
 el.textContent=text;
 return el;
}
function action(name,label,handler){
 const btn=node('button');
 btn.setAttribute('aria-label',label);
 btn.title=label;
 btn.append(icon(name));
 btn.onclick=handler;
 return btn;
}
function copyButton(text){
 const btn=action('copy','复制',async()=>{
  try {
   if(navigator.clipboard)await navigator.clipboard.writeText(text);
   else{
    const area=node('textarea');
    area.value=text;
    document.body.append(area);
    area.select();
    const ok=document.execCommand('copy');
    area.remove();
    if(!ok)throw Error();
   }
   btn.replaceChildren(icon('check'));
   setTimeout(()=>btn.replaceChildren(icon('copy')),1500);
  }catch{notice('浏览器不允许复制，请手动选择文字。')}
 });
 return btn;
}
const md=markdownit({html:false,breaks:true,linkify:false}).disable('image');
md.renderer.rules.link_open=(tokens,i,opts,env,renderer)=>{
 tokens[i].attrSet('rel','noopener noreferrer');
 tokens[i].attrSet('target','_blank');
 return renderer.renderToken(tokens,i,opts);
};
function renderMarkdown(el,text){
 // Raw HTML and embedded remote media are disabled. Render math only in prose.
 el.innerHTML=md.render(text);
 el.querySelectorAll('pre code').forEach(code=>{
  const raw=code.textContent,lang=code.className.replace('language-','');
  if(lang && hljs.getLanguage(lang) && raw.length<50000){
   code.innerHTML=hljs.highlight(raw,{language:lang}).value;
  }
  const copy=copyButton(raw);
  copy.append(document.createTextNode(lang+' 复制代码'));
  code.parentElement.prepend(copy);
 });
 const walk=document.createTreeWalker(el,NodeFilter.SHOW_TEXT);
 const texts=[];
 while(walk.nextNode())if(!walk.currentNode.parentElement.closest('code,pre,a')) texts.push(walk.currentNode);
 for(const part of texts){
  const pieces=part.data.split(/(\$\$[\s\S]+?\$\$|\$[^\n$]+?\$)/g);
  if(pieces.length<3)continue;
  part.replaceWith(...pieces.map((s,i)=>{
   if(!(i%2))return s;
   const n=s.startsWith('$$')?2:1,wrap=node(n===2?'div':'span');
   try{katex.render(s.slice(n,-n),wrap,{output:'mathml',displayMode:n===2,trust:false,maxExpand:300,maxSize:10})}
   catch{return s}
   return wrap;
  }));
 }
}
function message(role,text,reasoning='',images=[]){
 const box=node('article',role),body=node('div','body');
 if(role==='assistant')box.append(document.querySelector('.logo').cloneNode(true));
 if(reasoning){
  const info=node('details');
  info.append(node('summary','','思考过程'),document.createTextNode(reasoning));
  box.append(info);
 }
 if(images.length){
  const gallery=node('div','gallery');
  for(const src of images){
   const btn=node('button'),img=node('img');
   img.src=src;
   img.alt='查看图片';
   btn.append(img);
   btn.onclick=()=>{$('large').src=src;openPanel('preview','图片预览')};
   gallery.append(btn);
  }
  box.append(gallery);
 }
 if(role==='user')body.textContent=text;
 else renderMarkdown(body,text);
 box.append(body);
 $('messages').append(box);
 return box;
}
