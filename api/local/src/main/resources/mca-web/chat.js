'use strict';
const input=$('input'),scrollBox=$('scroll'),dialog=$('dialog');
const mobile=matchMedia('(max-width:760px)'),dark=matchMedia('(prefers-color-scheme:dark)');
const historyKey='mca.web.v1',keyName='mca_api_key';
let bearer='',chats=[],active,request=null,images=[],revision=0,editing=null;
const drafts=new Map();
function notice(text=''){
 $('error').textContent=text;
 $('error').hidden=!text;
}
function appearance(){
 const value=$('theme').value;
 document.documentElement.dataset.theme=value==='auto'?(dark.matches?'dark':'light'):value;
}
function sidebar(open){
 document.body.classList.toggle('drawer',open&&mobile.matches);
 document.body.classList.toggle('collapsed',!open&&!mobile.matches);
 $('shade').hidden=!open||!mobile.matches;
 if(mobile.matches)$('sidebar').inert=!open;
 else $('sidebar').inert=false;
}
function openPanel(id,title){
 if(mobile.matches)sidebar(false);
 dialog.querySelectorAll('section').forEach(section=>section.hidden=section.id!==id);
 $('title').textContent=title;
 dialog.showModal();
}
function settings(){
 $('apiKey').value=bearer;
 openPanel('config','连接与设置');
}
$('settings').onclick=$('connect').onclick=settings;
$('close').onclick=()=>dialog.close();
$('menu').onclick=()=>sidebar(true);
$('shade').onclick=$('collapse').onclick=()=>sidebar(false);
mobile.onchange=()=>sidebar(!mobile.matches);
dark.onchange=appearance;
$('theme').onchange=()=>{
 appearance();
 try{localStorage.setItem('mca.theme',$('theme').value)}catch{notice('外观仅本次生效。')}
};
$('forget').onclick=()=>{
 bearer=$('apiKey').value='';
 $('remember').checked=false;
 try{localStorage.removeItem(keyName)}catch{notice('浏览器拒绝清除，请检查站点存储。')}
 connection('连接设置');
};
$('saveKey').onclick=()=>{
 bearer=$('apiKey').value.trim();
 if(!bearer)return $('apiKey').focus();
 notice();
 try{
  if($('remember').checked)localStorage.setItem(keyName,bearer);
  else localStorage.removeItem(keyName);
 }catch{notice('浏览器存储不可用，请检查站点权限。')}
 dialog.close();
 connection('待验证');
 loadModels().catch(e=>notice(e.message));
};
function connection(label,ok=false){
 $('connection').textContent=label;
 $('connect').classList.toggle('online',ok);
}
function authHeaders(){
 return {'Content-Type':'application/json',Authorization:'Bearer '+bearer};
}
async function requestError(res){
 const json=await res.json().catch(()=>({}));
 const err=json.error||{};
 const detail=({401:'请检查本地 API Key',413:'请求过大，请缩小图片或新建对话',429:'推理资源正在使用，请稍后再试'})[res.status]||err.message||'请求失败';
 if(res.status===401)connection('检查 Key');
 return Error('HTTP '+res.status+' · '+detail+(err.param?' ('+err.param+')':''));
}
async function loadModels(signal){
 const seq=++revision;
 const res=await fetch('/v1/models',{signal,cache:'no-store'});
 if(!res.ok)throw await requestError(res);
 const list=(await res.json()).data.filter(item=>item.owned_by==='local'&&item.id);
 const first=list.find(item=>item.loaded === true);
 if(seq===revision){
  $('catalog').replaceChildren(...list.map(m=>node('p','',(m.loaded?'当前 · ':'')+(m.display_name||m.id)+(m.vision_ready?' · 支持识图':''))));
  $('modelText').textContent=first?(first.display_name||first.id):'未加载模型';
  if(!list.length)$('catalog').textContent='请在手机上导入聊天模型。';
 }
 return first;
}
$('model').onclick=()=>{openPanel('models','本地模型');$('refresh').click()};
$('refresh').onclick=()=>loadModels().catch(()=>{$('catalog').textContent='无法连接，请检查本地 API。'});
function persist(){
 if(active.messages.length&&!chats.includes(active))chats.unshift(active);
 try{localStorage.setItem(historyKey,JSON.stringify(chats))}
 catch{notice('浏览器存储空间不足，本次对话仅保留在当前页面。请导出后清理历史。')}
 historyList();
}
function historyList(){
 const term=$('search').value.trim().toLowerCase();
 const matches=chats.filter(c=>!term||c.title.toLowerCase().includes(term)||c.messages.some(m=>m.text.toLowerCase().includes(term)));
 $('history').replaceChildren(...matches.map(c=>{
  const btn=node('button',c===active?'active':'',c.title);
  btn.onclick=()=>select(c);
  btn.title=c.title;
  return btn;
 }));
 if(!matches.length)$('history').append(node('p','',term?'没有匹配的对话':'暂无对话'));
}
$('search').oninput=historyList;
function select(next={title:'',messages:[],params:{}}){
 if(request)return notice('请先停止生成，再切换对话。');
 if(active&&chats.includes(active)){
  if(input.value||images.length||editing!==null)drafts.set(active,{text:input.value,images,editing});
  else drafts.delete(active);
 }
 active=next;
 const draft=drafts.get(active);
 input.value=draft?.text||'';
 images=draft?.images||[];
 editing=draft?.editing??null;
 $('meter').textContent='';
 notice();
 if(mobile.matches)sidebar(false);
 historyList();
 attachments();
 render();
}
$('newChat').onclick=()=>select();
$('more').onclick=()=>{
 $('name').value=active.title;
 $('export').disabled=$('clearChat').disabled=$('rename').disabled=!active.messages.length||!!request;
 openPanel('options','对话选项');
};
$('rename').onclick=()=>{
 active.title=$('name').value.trim()||active.title;
 persist();
 dialog.close();
};
$('clearChat').onclick=()=>{
 if(!confirm('删除此对话及其图片？'))return;
 chats=chats.filter(c=>c!==active);
 drafts.delete(active);
 select();
 persist();
 dialog.close();
};
$('export').onclick=()=>{
 const content='# '+active.title+'\n\n'+active.messages.map(m=>'## '+(m.role==='user'?'我':'MCA')+'\n\n'+m.text+'\n'+(m.images||[]).map(s=>'![图片]('+s+')').join('\n')).join('\n\n');
 const link=node('a');
 link.href=URL.createObjectURL(new Blob([content],{type:'text/markdown'}));
 link.download=active.title.slice(0,48)+'.md';
 link.click();
 setTimeout(()=>URL.revokeObjectURL(link.href),5000);
};
$('params').onclick=()=>{
 $('temperature').value=active.params.temperature??'';
 $('tokens').value=active.params.max_tokens??'';
 openPanel('parameters','生成参数');
};
$('apply').onclick=()=>{
 const params={};
 for(const [id,key] of [['temperature','temperature'],['tokens','max_tokens']]){
  if(!$(id).reportValidity())return;
  if($(id).value!=='')params[key]=Number($(id).value);
 }
 active.params=params;
 dialog.close();
 persist();
};
$('cancelEdit').onclick=()=>{
 editing=null;
 input.value='';
 images=[];
 notice();
 attachments();
};
function resize(){
 input.style.height='auto';
 input.style.height=input.scrollHeight+'px';
 $('send').disabled=!!request||(!images.length&&!input.value.trim());
}
function attachments(){
 $('cancelEdit').hidden=editing===null;
 $('attachments').replaceChildren(...images.map((src,i)=>{
  const btn=action('x','移除图片',()=>{images.splice(i,1);attachments()});
  const img=node('img');
  img.src=src;
  img.alt='待发送';
  btn.prepend(img);
  btn.disabled=!!request;
  return btn;
 }));
 resize();
}
function addImages(files){
 const target=images;
 for(const file of files){
  if(!/^image\/(png|jpeg|webp)$/.test(file.type)||file.size>8*1024*1024){
   notice('请选择 8 MB 以内的 PNG、JPEG 或 WebP 图片。');
   continue;
  }
  const reader=new FileReader();
  reader.onload=()=>{
   if(target!==images||request)return;
   if(images.length>=4)return notice('每轮最多附加 4 张图片。');
   images.push(reader.result);
   attachments();
  };
  reader.onerror=()=>notice('无法读取图片。');
  reader.readAsDataURL(file);
 }
}
$('pickImage').onclick=()=>$('imageInput').click();
$('imageInput').onchange=e=>{addImages(e.target.files);e.target.value=''};
input.onpaste=e=>{if(e.clipboardData.files.length)addImages(e.clipboardData.files)};
document.ondragover=e=>{e.preventDefault();document.body.classList.add('drag')};
document.ondragleave=()=>document.body.classList.remove('drag');
document.ondrop=e=>{
 e.preventDefault();
 document.ondragleave();
 if(!request&&!dialog.open)addImages(e.dataTransfer.files);
};
function bottom(){scrollBox.scrollTop=scrollBox.scrollHeight}
function render(){
 $('messages').replaceChildren();
 document.body.classList.toggle('empty',!active.messages.length);
 active.messages.forEach((m,i)=>{
  const box=message(m.role,m.text,m.reasoning,m.images);
  const actions=node('div','row actions');
  actions.append(copyButton(m.text));
  if(m.role==='user')actions.append(action('pen','编辑并重新发送',()=>{
   if(request)return;
   input.value=m.text;
   images=[...(m.images||[])];
   editing=i;
   attachments();
   notice('编辑后发送将创建对话分支，原对话保留。');
   input.focus();
  }));
  if(i===active.messages.length-1&&m.role==='assistant'&&i>0){
   actions.append(action('refresh','重新生成',()=>send(i-1)));
  }
  box.append(actions);
 });
 resize();
 bottom();
}
function wire(m){
 if(!m.images?.length)return {role:m.role,content:m.text};
 return {role:'user',content:[{type:'text',text:m.text},...m.images.map(url=>({type:'image_url',image_url:{url,detail:'auto'}}))]};
}
async function stream(res,update){
 const reader=res.body.getReader(),decoder=new TextDecoder();
 let buffer='',text='',reasoning='',usage;
 try{
  while(true){
   const chunk=await reader.read();
   buffer+=decoder.decode(chunk.value,{stream:!chunk.done});
   const lines=buffer.split('\n');
   buffer=chunk.done?'':lines.pop();
   for(const line of lines){
    if(!line.startsWith('data:'))continue;
    const data=line.slice(5).trim();
    if(data==='[DONE]')return {text,reasoning,usage};
    if(!data)continue;
    const json=JSON.parse(data);
    if(json.error)throw Error(json.error.message||String(json.error));
    const delta=json.choices?.[0]?.delta||{};
    text+=delta.content||'';
    reasoning+=delta.reasoning_content||'';
    usage=json.usage||usage;
    update(text,reasoning);
   }
   if(chunk.done)throw Error('连接中断，请重试。');
  }
 }finally{await reader.cancel().catch(()=>{})}
}
function busy(on){
 $('send').hidden=on;
 $('stop').hidden=!on;
 for(const id of ['input','pickImage','newChat','params','settings','connect','more'])$(id).disabled=on;
 attachments();
}
async function send(retry=null){
 if(request)return;
 if(!bearer)return settings();
 if(retry!==null&&editing!==null)return notice('请先完成或取消编辑。');
 const text=input.value.trim();
 if(retry===null&&!text&&!images.length)return;
 const user=retry===null?{role:'user',text:text||'请描述这张图片。',images:[...images]}:active.messages[retry];
 const previous=active.messages.slice(0,retry??editing??active.messages.length);
 const requestHistory=previous.map(wire),userMessage=wire(user);
 const controller=new AbortController(),signal=controller.signal;
 request=controller;
 busy(true);
 notice();
 $('meter').textContent='正在连接…';
 let posted=false;
 const timer=setTimeout(()=>controller.abort(),15000);
 const start=performance.now();
 try{
  const model=await loadModels(signal);
  clearTimeout(timer);
  if(!model)throw Error('请先在手机 MCA 加载聊天模型。');
  const modelId=model.id;
  const body=JSON.stringify({ model: modelId, messages: requestHistory.concat(userMessage), stream:true,
   temperature:active.params.temperature,max_tokens:active.params.max_tokens });
  if(new Blob([body]).size>8*1024*1024)throw Error('请求超过 8 MB，请缩小图片或新建对话。');
  document.body.classList.remove('empty');
  if(retry!==null||editing!==null){
   while($('messages').children.length>previous.length)$('messages').lastChild.remove();
  }
  message('user',user.text,'',user.images);
  const box=message('assistant',''),answer=box.querySelector('.body');
  answer.style.whiteSpace='pre-wrap';
  answer.textContent='正在思考…';
  bottom();
  posted=controller.posted=true;
  const res=await fetch('/v1/chat/completions',{method:'POST',headers:authHeaders(),signal,body});
  if(!res.ok)throw await requestError(res);
  connection('已连接',true);
  const result=await stream(res,(partial,thought)=>{
   const follow=scrollBox.scrollHeight-scrollBox.scrollTop-scrollBox.clientHeight<96;
   answer.textContent=partial||thought||'正在思考…';
   if(follow)bottom();
  });
  if(!result.text)throw Error('未收到有效回答，请重试。');
  if(editing!==null&&retry===null){
   drafts.delete(active);
   active={title:'',messages:[],params:{...active.params}};
  }
  active.messages=[...previous,user,{role:'assistant',text:result.text,reasoning:result.reasoning}];
  if(!active.title)active.title=user.text.slice(0,36);
  if(retry===null){images=[];input.value='';editing=null}
  const elapsed=Math.max(0.001,(performance.now()-start)/1000);
  const tokens=result.usage?.completion_tokens;
  $('meter').textContent=(tokens?tokens+' tokens · ':'')+(tokens&&elapsed>=1?(tokens/elapsed).toFixed(1)+' t/s · ':'')+(elapsed<0.1?'<0.1':elapsed.toFixed(1))+' s';
  persist();
 }catch(e){
  $('meter').textContent='';
  notice(signal.aborted?'已停止生成。':e.message);
 }finally{
  clearTimeout(timer);
  if(posted&&signal.aborted&&controller.pendingStop)await controller.pendingStop;
  request=null;
  busy(false);
  render();
 }
}
$('stop').onclick=()=>{
 if(!request||request.signal.aborted)return;
 request.abort();
 if(request.posted){
  const stop=new AbortController();
  const timeout=setTimeout(()=>stop.abort(),5000);
  request.pendingStop=fetch('/v1/generate/stop',{method:'POST',headers:authHeaders(),signal:stop.signal})
   .then(res=>{if(!res.ok)throw Error()})
   .catch(()=>notice('网页已停止接收，请在手机确认推理是否结束。'))
   .finally(()=>clearTimeout(timeout));
 }
};
$('send').onclick=()=>send();
input.oninput=resize;
input.onkeydown=e=>{
 if(e.key==='Enter'&&!e.shiftKey&&!e.isComposing&&!mobile.matches){e.preventDefault();send()}
};
document.querySelectorAll('[data-prompt]').forEach(btn=>btn.onclick=()=>{
 input.value=btn.dataset.prompt;
 resize();
 input.focus();
});
try{
 bearer=localStorage.getItem(keyName)||'';
 $('remember').checked=!!bearer;
 $('theme').value=localStorage.getItem('mca.theme')||'auto';
 const stored=JSON.parse(localStorage.getItem(historyKey)||'[]');
 if(Array.isArray(stored))chats=stored.filter(c=>c?.title&&Array.isArray(c.messages)&&c.params);
}catch{notice('会话存储不可用。')}
appearance();
sidebar(!mobile.matches);
select(chats[0]);
connection(bearer?'待验证':'连接设置');
loadModels().catch(()=>notice('无法连接本地 API，请检查手机服务。'));
