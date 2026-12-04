'use strict';
viewInfo.attendance=['EVERY WORKDAY, ACCOUNTED FOR','Attendance with accountability.','Server-confirmed check-in/out, flexible shifts and transparent corrections.','Attendance'];
let attRows=[],attShown=200,attGeneration=0;
const attStatus=s=>String(s).replaceAll('_',' ');
const attEmployee=id=>id===0?'Company default':employeeList.find(e=>e.id===id)?.name||'Employee '+id;
const attTime=s=>s?datefmt(s):'—';
function renderAttendanceRows(){
 $('#att-table').innerHTML=attRows.length?table(['EMPLOYEE / DATE','STATUS','SHIFT / MODE','CHECK IN · IST','CHECK OUT · IST','ELAPSED','ACTIONS'],attRows.slice(0,attShown).map(r=>`<tr><td><strong>${esc(r.name)}</strong><br>${esc(r.date)}</td><td>${esc(attStatus(r.status))}${r.checkout_missing?'<br><span class="danger">Check-out missing</span>':''}${r.pending_correction?'<br>Correction pending':''}</td><td>${esc(r.policy?.name||'Not configured')}<br>${esc(r.policy?`${r.policy.start_time}–${r.policy.end_time} · ${r.policy.work_mode}`:'')}</td><td>${esc(attTime(r.check_in))}</td><td>${esc(attTime(r.check_out))}</td><td>${r.duration_seconds==null?'—':fmtTime(r.duration_seconds)}</td><td><button class="text-button" ${!r.policy||r.date>localDate()||r.pending_correction?'disabled title="Requires configured past/today date without pending correction"':''} data-att-correct="${r.employee_id}" data-date="${r.date}">Correct times</button> <button class="text-button" data-att-history="${r.employee_id}" data-date="${r.date}">History</button>${!r.check_in&&r.policy&&r.date<=localDate()&&!r.pending_correction?` <button class="text-button" data-att-mark="${r.employee_id}" data-date="${r.date}" data-revision="${r.revision}">Mark status</button>`:''}</td></tr>`).join('')):empty('No employee-days','Add employees or adjust dates.');
 $('#att-more').hidden=attShown>=attRows.length;
}
async function loadAttendance(refreshId){
 const generation=++attGeneration;
 $('#att-table').innerHTML='<div class="info-box">Loading attendance…</div>';
 const p=params();
 const [report,policies,requests,calendar]=await Promise.all([
  api('/api/admin/attendance?'+p),api('/api/admin/attendance/settings'),api('/api/admin/attendance/requests?status='+$('#att-request-status').value),api('/api/admin/attendance/calendar?'+p)
 ]);
 if(generation!==attGeneration||view!=='attendance'||refreshId!==refreshVersion)return;
 attRows=report.rows;attShown=200;renderAttendanceRows();
 const present=attRows.filter(r=>['present','late'].includes(r.status)).length,late=attRows.filter(r=>r.status==='late').length,missing=attRows.filter(r=>r.checkout_missing).length;
 $('#att-summary').textContent=`${attRows.length} employee-days · ${present} checked in (${late} late) · ${missing} missing checkouts. Refreshed ${datefmt(report.server_time)} IST. Elapsed time does not deduct breaks or verify productive work.`;
 $('#att-policies').innerHTML=policies.policies.length?table(['SCOPE','EFFECTIVE FROM','SHIFT','GRACE','WEEKLY OFF','MODE'],policies.policies.map(p=>`<tr><td>${esc(attEmployee(p.employee_id))}</td><td>${esc(p.effective_from)}<br>Revision #${p.id}</td><td>${esc(p.policy?`${p.policy.name} · ${p.policy.start_time}–${p.policy.end_time}`:'Inherit company policy')}</td><td>${p.policy?.grace_minutes??'—'} min</td><td>${esc(p.policy?.weekly_off.map(d=>['Mon','Tue','Wed','Thu','Fri','Sat','Sun'][d]).join(', ')||'None')}</td><td>${esc(p.policy?.work_mode||'Inherited')}</td></tr>`).join('')):empty('Attendance not configured','Configure your first company shift. Employees cannot check in until a policy applies.');
 $('#att-requests').innerHTML=requests.rows.length?table(['EMPLOYEE / DATE','PROPOSED · IST','EMPLOYEE REASON','DECISION'],requests.rows.map(r=>`<tr><td>${esc(r.name)}<br>${esc(r.date)}</td><td>${esc(attTime(r.check_in))}<br>${esc(attTime(r.check_out))}</td><td>${esc(r.reason)}</td><td>${r.status==='pending'?`<button class="text-button" data-att-decide="${r.id}" data-approve="true">Approve</button> <button class="text-button danger" data-att-decide="${r.id}" data-approve="false">Reject</button>`:esc(r.status+' · '+r.decision_reason)}</td></tr>`).join('')):empty('No '+$('#att-request-status').value+' requests','Attendance corrections will appear here.');
 $('#att-calendar').innerHTML=calendar.rows.length?table(['SCOPE','DATE','TYPE','REASON'],calendar.rows.map(r=>`<tr><td>${esc(attEmployee(r.employee_id))}</td><td>${esc(r.date)}</td><td>${esc(attStatus(r.kind))}</td><td>${esc(r.reason)}</td></tr>`).join('')):empty('No calendar exceptions','Weekly offs still follow the assigned policy.');
}
$('#att-more').onclick=()=>{attShown+=200;renderAttendanceRows()};
$('#att-request-status').onchange=refresh;
function attScope(includeCompany=true){return (includeCompany?'<option value="">Company default / all employees</option>':'')+employeeList.map(e=>`<option value="${e.id}">${esc(e.name)}${e.active?'':' (disabled)'}</option>`).join('')}
function attDialog(title,html,submit){
 let old=$('#att-dialog');if(old)old.remove();const commandId=crypto.randomUUID();const d=document.createElement('dialog');d.id='att-dialog';
 d.innerHTML=`<form><div class="dialog-heading"><h2>${esc(title)}</h2><button type="button" aria-label="Close" id="att-close">×</button></div>${html}<p class="error" role="alert" id="att-error"></p><button type="submit" class="primary wide">Save / confirm</button></form>`;
 document.body.appendChild(d);$('#att-close').onclick=()=>d.close();
 d.querySelector('form').onsubmit=async e=>{e.preventDefault();const b=d.querySelector('[type=submit]');b.disabled=true;try{const form=new FormData(e.target);form.set('request_id',commandId);await submit(form);d.close();toast('Attendance change saved.');await refresh()}catch(e){$('#att-error').textContent=e.message}finally{b.disabled=false}};d.showModal();return d;
}
const attReason='<label>Reason (required)<textarea name="reason" required minlength="3" maxlength="400" style="width:100%;min-height:70px"></textarea></label>';
const attPost=(path,body)=>api('/api/admin/attendance/'+path,{method:'POST',body:JSON.stringify(body)});
$('#att-policy-add').onclick=()=>{
 const d=attDialog('Configure an attendance shift',`<p>Effective today or later. This creates an immutable revision, not a rewrite of punched history. Employee policy remains assigned until changed or set to inherit.</p><label>Scope<select name="employee_id" style="width:100%">${attScope()}</select></label><label>Effective from (IST)<input name="effective_from" type="date" min="${localDate()}" value="${localDate()}" required></label><label><input name="inherit" type="checkbox" style="width:auto"> Revert this employee to company policy</label><fieldset id="att-policy-fields"><label>Shift name<input name="name" minlength="2" maxlength="60" required placeholder="e.g. Sales day shift"></label><label>Start time (IST)<input name="start_time" type="time" required></label><label>End time (IST)<input name="end_time" type="time" required></label><label>Grace minutes<input name="grace_minutes" type="number" min="0" max="180" required value="0"></label><p>Weekly off (no days selected = every day working)</p>${['Mon','Tue','Wed','Thu','Fri','Sat','Sun'].map((x,i)=>`<label style="display:inline-block;margin:8px"><input type="checkbox" name="weekly_off" value="${i}" style="width:auto"> ${x}</label>`).join('')}<label>Work mode<select name="work_mode"><option value="office">Office</option><option value="field">Field</option><option value="remote">Remote</option></select></label></fieldset>${attReason}`,async f=>{
  const employee_id=f.get('employee_id')?Number(f.get('employee_id')):null;
  if(f.has('inherit')&&!employee_id)throw Error('Company policy cannot inherit. Select one employee.');
  const policy=f.has('inherit')?null:{name:f.get('name'),start_time:f.get('start_time'),end_time:f.get('end_time'),grace_minutes:Number(f.get('grace_minutes')),weekly_off:f.getAll('weekly_off').map(Number),work_mode:f.get('work_mode')};
  await attPost('settings',{employee_id,effective_from:f.get('effective_from'),policy,reason:f.get('reason')});
 });d.querySelector('[name=inherit]').onchange=e=>$('#att-policy-fields').disabled=e.target.checked;
};
$('#att-calendar-add').onclick=()=>attDialog('Calendar exception',`<label>Scope<select name="employee_id">${attScope()}</select></label><label>From (IST)<input name="start" type="date" min="${localDate()}" value="${localDate()}" required></label><label>Through (IST)<input name="end" type="date" min="${localDate()}" value="${localDate()}" required></label><label>Type<select name="kind"><option value="holiday">Holiday</option><option value="leave">Leave (one employee)</option><option value="weekly_off">Weekly off</option><option value="working">Working-day override</option><option value="inherit">Remove this exception / inherit</option></select></label>${attReason}`,f=>attPost('calendar',{employee_id:f.get('employee_id')?Number(f.get('employee_id')):null,start:f.get('start'),end:f.get('end'),kind:f.get('kind'),reason:f.get('reason')}));
$('#attendance-view').onclick=async event=>{
 const b=event.target.closest('button');if(!b)return;
 try{
  if(b.dataset.attDecide){attDialog('Review correction',`<p>${b.dataset.approve==='true'?'Approve the proposed times':'Reject without changing attendance'}? This is an audited decision.</p>${attReason}`,f=>attPost('requests/'+b.dataset.attDecide+'/decision',{approve:b.dataset.approve==='true',reason:f.get('reason')}));}
  if(b.dataset.attCorrect){const employee_id=Number(b.dataset.attCorrect),day=b.dataset.date;
   attDialog('Correct attendance times',`<p>${esc(attEmployee(employee_id))} · shift date ${esc(day)}. Enter local IST timestamps; checkout may be the next date for night shifts. This creates a pending correction; review and approve it below. Changes are audited.</p><label>Check in (IST)<input name="check_in" type="datetime-local" required></label><label>Check out (IST, optional)<input name="check_out" type="datetime-local"></label>${attReason}`,f=>attPost('corrections',{employee_id,request_id:f.get('request_id'),date:day,check_in:f.get('check_in')+':00+05:30',check_out:f.get('check_out')?f.get('check_out')+':00+05:30':null,reason:f.get('reason')}));}
  if(b.dataset.attMark){const employee_id=Number(b.dataset.attMark),day=b.dataset.date;
   attDialog('Explicit attendance status',`<p>${esc(attEmployee(employee_id))} · ${esc(day)}. Only dates without punches/pending correction can be marked. Revisions are checked. No automatic absence based on calls.</p><label>Status<select name="kind"><option value="absent">Absent</option><option value="leave">Leave</option><option value="holiday">Holiday</option><option value="weekly_off">Weekly off</option></select></label>${attReason}`,f=>attPost('status',{employee_id,date:day,expected_revision:Number(b.dataset.revision),kind:f.get('kind'),reason:f.get('reason')}));}
  if(b.dataset.attHistory){const r=await api('/api/admin/attendance/history?'+new URLSearchParams({employee_id:b.dataset.attHistory,date:b.dataset.date}));
   const d=attDialog('Attendance change history','<p>Includes actual check-in/out and approved/admin changes. Timestamps in stored snapshots are UTC.</p><div id="att-history-body"></div>',async()=>{});d.querySelector('[type=submit]').hidden=true;
   $('#att-history-body').innerHTML=r.rows.length?r.rows.map(x=>`<section class="info-box" style="display:block"><strong>${esc(datefmt(x.at))} · ${esc(x.actor)}</strong><p>${esc(x.reason)}</p><details><summary>Before / after snapshots</summary><pre style="white-space:pre-wrap;overflow-wrap:anywhere">${esc(JSON.stringify({before:JSON.parse(x.before_json),after:JSON.parse(x.after_json)},null,2))}</pre></details></section>`).join(''):empty('No changes recorded');}
 }catch(e){toast(e.message)}
};
$('#att-export').onclick=async()=>{const b=$('#att-export');b.disabled=true;try{
 const r=await fetch('/api/admin/attendance/export.xlsx?'+params());if(!r.ok){if(r.status===401)showLogin();throw Error('Attendance export failed ('+r.status+'). Check the selected dates.');}
 const u=URL.createObjectURL(await r.blob()),a=document.createElement('a');a.href=u;a.download='Attendance_'+$('#start-date').value+'_'+$('#end-date').value+'.xlsx';a.click();setTimeout(()=>URL.revokeObjectURL(u),1000);
}catch(e){toast(e.message)}finally{b.disabled=false}};
