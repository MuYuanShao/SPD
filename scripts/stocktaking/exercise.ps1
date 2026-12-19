$base='http://127.0.0.1:11818/api'
$login=Invoke-RestMethod "$base/auth/login" -Method Post -ContentType application/json -Body (@{username='admin';password=$env:SPD_E2E_PASSWORD}|ConvertTo-Json)
$headers=@{Authorization="Bearer $($login.data.token)"}
function Invoke-Sheet($method,$path,$body=$null){
 $a=@{Headers=$headers;Method=$method;Uri="$base/inventory/stocktaking/$path";ContentType='application/json; charset=utf-8'}
 if($body){$a.Body=($body|ConvertTo-Json -Depth 7)}
 try{$r=Invoke-RestMethod @a}catch{throw "$path $($_.ErrorDetails.Message)"}
 if(!$r.data){throw "$path $($r.message)"}
 Write-Host $path $r.data.status
 $r.data
}
$o=Invoke-Sheet Get options
$w=$o.warehouses[0].warehouseId
$d=$o.departments[0].deptId
Invoke-FixtureSql "use pdverify;insert ignore into warehouse_product_binding(warehouse_id,product_id) select $w,product_id from product where deleted=0 and status=1 limit 5;"
$b=@{requestKey=[guid]::NewGuid().ToString();warehouseId=$w;deptId=$o.warehouses[0].deptId;scopes=@('chargeable','nonChargeable');includeZeroStock=$true}
$other=$o.departments[1].deptId
Invoke-FixtureSql @"
use pdverify;
update warehouse set dept_id=$d where warehouse_id=$w;
insert into sys_role(role_name,role_code,data_scope,status) values ('Stock counter','pd_counter',2,1);
set @role=last_insert_id();
insert into sys_role_perm(role_id,perm_id) select @role,perm_id from sys_permission where perm_code like 'stocktaking-management%';
insert into sys_user(username,password,real_name,dept_id) select 'counterA',password,'A',$d from sys_user where username='admin';
insert into sys_user(username,password,real_name,dept_id) select 'counterB',password,'B',$other from sys_user where username='admin';
insert into sys_user(username,password,real_name,dept_id) select 'reviewerA',password,'Reviewer',$d from sys_user where username='admin';
insert into sys_user_role(user_id,role_id) select user_id,@role from sys_user where username in ('counterA','counterB','reviewerA');
update approval_flow_step s join approval_flow f on s.flow_id=f.flow_id
 join sys_role r on r.role_code='admin'
 set f.data_scope=1,s.data_scope=1,s.role_id=r.role_id,s.approver_type='role',s.allow_self_approve=1
 where f.feature_code in ('purchase-management','receiving-acceptance','department-requisition');
update approval_flow_step s join approval_flow f on s.flow_id=f.flow_id
 set s.role_id=@role,s.approver_type='role',s.allow_self_approve=0,s.min_approvals=1
 where f.feature_code='stocktaking-management';
insert into pending_product_approval_action(application_id,approval_round,step_order,actor_id,action,from_status,to_status)
 select a.application_id,1,1,u.user_id,'approve','pending','approved' from pending_product_application a
 join sys_user u on u.username='admin' limit 3;
select min(product_id),max(product_id) into @h,@q from product where deleted=0;
select product_id into @m from product where product_id not in (@h,@q) limit 1;
update product set is_high_value=(product_id=@h),is_quota_managed=(product_id=@q),status=1 where product_id in (@h,@m,@q);
insert into inventory_batch(system_batch_no,product_id,batch_unit_price) values ('B1',@h,10);
set @bh=last_insert_id();
insert into inventory_batch(system_batch_no,product_id,batch_unit_price) values ('B2',@m,10);
set @bm=last_insert_id();
update inventory_batch set expire_date='2090-01-01' where batch_id=@bm;
insert into inventory_batch(system_batch_no,product_id,batch_unit_price,initial_stock,expire_date)
 values ('OPENING',@m,10,1,'2099-01-01');
set @opening=last_insert_id();
insert into inventory_balance(warehouse_id,product_id,batch_id,available_qty,location_id)
 values ($w,@h,@bh,1,NULL),($w,@m,@bm,9,NULL),($w,@m,@opening,1,(select min(location_id) from warehouse_location where warehouse_id=$w));
insert into udi_trace_code(udi_code,unique_code,product_code,product_name,trace_scope,current_status) values ('UDI1','HIGH1','P1','H','high_value','in_stock');
insert into inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) values (@bh,last_insert_id(),0,$w,'in_stock');
insert into quota_package_template(template_code,template_name) values ('T1','T1');
set @t=last_insert_id();
insert into udi_trace_code(udi_code,unique_code,product_code,product_name,trace_scope,current_status) values ('UDI2','QUOTA1','P2','Q','low_value_quota_pack','available');
insert into quota_package_label(label_no,template_id,warehouse_id,product_id,package_quantity,status,trace_code_id) values ('PACK1',@t,$w,@q,5,'available',last_insert_id());
"@
$b.deptId=$d
$env:SPD_TEST_SHEET=(Invoke-Sheet Post sheets $b).stocktakingNo
if ((Invoke-Sheet Post sheets $b).stocktakingNo -ne $env:SPD_TEST_SHEET) { throw 'Duplicate stocktaking sheet' }
$env:SPD_TEST_WAREHOUSE="$w"
$env:SPD_TEST_DEPT="$d"
npx playwright test --config scripts/stocktaking/playwright.config.ts tests/e2e/stocktaking.isolated.spec.ts --workers=1 --reporter=list --output "$runtime/results"
if($LASTEXITCODE){throw 'Browser acceptance failed'}
$ledger=Invoke-FixtureSql "use pdverify;select count(*) from inventory_event e join inventory_batch b using(batch_id) where event_type='stocktaking_loss' and qty_change=-1 and ((b.system_batch_no='OPENING' and qty_after=0 and e.location_id is not null) or (b.system_batch_no='B2' and qty_after=8));"
if($ledger[-1] -ne '2'){throw 'Inventory event mismatch'}
Write-Host 'Verified loss -2, balance 8'
