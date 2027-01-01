<?php
declare(strict_types=1);
/* 独立处理 PK 请求，不启动后台会话，也不执行密码初始化。 */
date_default_timezone_set('Asia/Shanghai');
header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');

class PKError extends RuntimeException { public int $status; public function __construct(string $message,int $status=400){parent::__construct($message);$this->status=$status;} }
function pk_out(array $data,int $status=200): void { http_response_code($status);echo json_encode($data,JSON_UNESCAPED_UNICODE|JSON_UNESCAPED_SLASHES|JSON_INVALID_UTF8_SUBSTITUTE);exit; }
function pk_fail(string $message,int $status=400): void { throw new PKError($message,$status); }
function pk_require_open(PDO $db): void { $flag=pk_get($db,"SELECT v FROM config WHERE k='pk_enabled'");if(!$flag||$flag['v']!=='1')pk_fail('PK模式已关闭',403); }
function pk_now_ms(): int { return (int)round(microtime(true)*1000); }
function pk_tx(PDO $db): void { $db->exec('BEGIN IMMEDIATE'); }
function pk_commit(PDO $db): void { $db->exec('COMMIT'); }
function pk_rollback(PDO $db): void { try{$db->exec('ROLLBACK');}catch(Throwable $ignored){} }
function pk_get(PDO $db,string $sql,array $params=[]): ?array { $q=$db->prepare($sql);$q->execute($params);$row=$q->fetch(PDO::FETCH_ASSOC);return $row===false?null:$row; }
function pk_all(PDO $db,string $sql,array $params=[]): array { $q=$db->prepare($sql);$q->execute($params);return $q->fetchAll(PDO::FETCH_ASSOC); }
function pk_exec(PDO $db,string $sql,array $params=[]): void { $q=$db->prepare($sql);$q->execute($params); }
function pk_text($value,int $max,string $label,bool $allowEmpty=false): string { if(!is_string($value)&&!is_numeric($value))pk_fail($label.'无效');$s=trim((string)$value);if((!$allowEmpty&&$s==='')||strlen($s)>$max||!preg_match('//u',$s)||preg_match('/[\x00-\x1f\x7f]/',$s))pk_fail($label.'无效');return $s; }
function pk_songs(): array { global $db;static $songs=null;if($songs===null){$items=json_decode((string)file_get_contents(__DIR__.'/songs.json'),true);if(!is_array($items))pk_fail('歌曲资料不可用',503);$songs=[];foreach($items as $item)$songs[(string)$item['id']]=$item;if(pk_get($db,"SELECT name FROM sqlite_master WHERE type='table' AND name='reported_songs'")){foreach(pk_all($db,'SELECT id,title,artist,version FROM reported_songs WHERE enabled=1') as $r){if(isset($songs[$r['id']]))continue;$script=(string)($_SERVER['SCRIPT_NAME']??'/api/default.php');$songs[$r['id']]=['id'=>$r['id'],'title'=>$r['title'],'artist'=>$r['artist'],'version'=>$r['version'],'cover'=>'','cover_url'=>$script.'?action=song_cover&id='.rawurlencode($r['id'])];}}}return $songs; }
function pk_song(string $id): array { $songs=pk_songs();if(!isset($songs[$id]))pk_fail('歌曲 ID 不存在',400);return $songs[$id]; }
function pk_library($value): array {
 if(is_string($value))$value=json_decode($value,true);
 if(!is_array($value)||!array_is_list($value)||count($value)>5000)pk_fail('song_ids 必须是最多 5000 个歌曲 ID 的数组');
 $known=pk_songs();$set=[];foreach($value as $item){$id=pk_text($item,128,'歌曲 ID');if(isset($known[$id]))$set[$id]=true;}return array_keys($set);
}
function pk_image(): ?array {
 if(empty($_FILES['avatar'])||$_FILES['avatar']['error']===UPLOAD_ERR_NO_FILE)return null;
 $f=$_FILES['avatar'];if($f['error']!==UPLOAD_ERR_OK||$f['size']<1||$f['size']>2*1024*1024)pk_fail('头像上传失败或大于 2 MB');
 $info=@getimagesize($f['tmp_name']);$mime=$info['mime']??'';if(!in_array($mime,['image/jpeg','image/png','image/webp'],true)||$info[0]>6000||$info[1]>6000)pk_fail('头像须为 JPG、PNG 或 WebP');
 return [file_get_contents($f['tmp_name']),$mime];
}
function pk_region(PDO $db,string $ip): string {
 if(!filter_var($ip,FILTER_VALIDATE_IP))return '未知地区';
 $local=!filter_var($ip,FILTER_VALIDATE_IP,FILTER_FLAG_NO_PRIV_RANGE|FILTER_FLAG_NO_RES_RANGE);$cacheKey=$local?'__server_egress__':$ip;$now=time();
 $row=pk_get($db,'SELECT region FROM ipgeo WHERE ip=? AND expires>?',[$cacheKey,$now]);if($row)return $row['region'];
 $url='https://ipwho.is/'.($local?'':rawurlencode($ip)).'?lang=zh-CN&fields=success,country,region';$data=false;
 if(function_exists('curl_init')){$ch=curl_init($url);curl_setopt_array($ch,[CURLOPT_RETURNTRANSFER=>true,CURLOPT_TIMEOUT=>3,CURLOPT_CONNECTTIMEOUT=>2,CURLOPT_FOLLOWLOCATION=>false]);$data=curl_exec($ch);curl_close($ch);}
 elseif(ini_get('allow_url_fopen'))$data=@file_get_contents($url,false,stream_context_create(['http'=>['timeout'=>3]]));
 $region='未知地区';if(is_string($data)){$v=json_decode($data,true);if(!empty($v['success'])){$parts=array_filter([(string)($v['country']??''),(string)($v['region']??'')]);if($parts)$region=implode(' · ',array_unique($parts));}}
 $ttl=$region==='未知地区'?300:($local?3600:2592000);try{pk_exec($db,'INSERT OR REPLACE INTO ipgeo(ip,region,expires) VALUES(?,?,?)',[$cacheKey,$region,$now+$ttl]);}catch(Throwable $ignored){}return $region;
}
function pk_profile(PDO $db,string $id,array $input,?array $avatar): void {
 $nickname=pk_text($input['nickname']??'',128,'昵称',true);$bili=pk_text($input['bilibili_uid']??'',20,'Bilibili UID',true);if($bili!==''&&!preg_match('/^[1-9][0-9]{0,19}$/',$bili))pk_fail('Bilibili UID 必须是正整数');
 pk_exec($db,'INSERT OR IGNORE INTO players(id) VALUES(?)',[$id]);if($nickname!=='')pk_exec($db,'UPDATE players SET nickname=? WHERE id=?',[$nickname,$id]);if($bili!=='')pk_exec($db,'UPDATE players SET bilibili_uid=? WHERE id=?',[$bili,$id]);
 if($avatar){$q=$db->prepare('UPDATE players SET avatar=?,avatar_type=? WHERE id=?');$q->bindValue(1,$avatar[0],PDO::PARAM_LOB);$q->bindValue(2,$avatar[1]);$q->bindValue(3,$id);$q->execute();}
}
function pk_match(PDO $db,string $id): array { if(!preg_match('/^[a-f0-9]{32}$/',$id))pk_fail('PK 编号无效');$m=pk_get($db,'SELECT * FROM pk_matches WHERE id=?',[$id]);if(!$m)pk_fail('PK 不存在',404);return $m; }
function pk_auth_member(PDO $db,string $id): array {
 $token=(string)($_SERVER['HTTP_X_PK_TOKEN']??'');if(!preg_match('/^[a-f0-9]{64}$/',$token))pk_fail('缺少或无效的参赛凭证',401);
 $m=pk_get($db,'SELECT * FROM pk_members WHERE match_id=? AND token_hash=?',[$id,hash('sha256',$token)]);if(!$m)pk_fail('参赛凭证无效',403);return $m;
}
function pk_active(PDO $db,string $id): array { return pk_all($db,"SELECT * FROM pk_members WHERE match_id=? AND status='active' ORDER BY joined_at,player_id",[$id]); }
function pk_end(PDO $db,string $id,string $status,string $reason,int $now): void {
 pk_exec($db,'UPDATE pk_matches SET status=?,end_reason=?,ended_at=?,room_code=NULL,password_hash=NULL WHERE id=?',[$status,$reason,$now,$id]);
 pk_exec($db,'UPDATE pk_members SET song_ids=NULL WHERE match_id=?',[$id]);
}
function pk_prepare(PDO $db,string $id,int $now): void {
 pk_exec($db,"UPDATE pk_matches SET status='preparing',ready_deadline=? WHERE id=? AND status='waiting'",[$now+60,$id]);
 pk_exec($db,'UPDATE pk_members SET song_ids=NULL WHERE match_id=?',[$id]);
}
function pk_finalize(PDO $db,string $id,int $now): void {
 $members=pk_all($db,"SELECT player_id,score,joined_at FROM pk_members WHERE match_id=? AND status='active' AND finished=1 ORDER BY score DESC,joined_at,player_id",[$id]);
 $top=null;$previous=null;$rank=0;$i=0;foreach($members as $m){$i++;$score=(int)$m['score'];if($previous===null||$score!==$previous)$rank=$i;if($top===null)$top=$score;$previous=$score;pk_exec($db,'INSERT OR IGNORE INTO pk_results(match_id,player_id,score,rank,won,player_count,ended_at) VALUES(?,?,?,?,?,?,?)',[$id,$m['player_id'],$score,$rank,$score===$top?1:0,count($members),$now]);}
 pk_end($db,$id,'completed','finished',$now);
}
function pk_advance(PDO $db,string $id,int $now): array {
 $m=pk_match($db,$id);$active=pk_active($db,$id);$count=count($active);
 if($m['status']==='waiting'&&$now>=(int)$m['join_deadline']){if($count>=2&&!empty($m['song_id']))pk_prepare($db,$id,$now);else pk_end($db,$id,'cancelled',$count<2?'not_enough_players':'song_not_selected',$now);}
 elseif($m['status']==='preparing'){
  if($count<2)pk_end($db,$id,'cancelled','not_enough_players',$now);
  elseif($now>=(int)$m['ready_deadline'])pk_end($db,$id,'cancelled','ready_timeout',$now);
  elseif(count(array_filter($active,fn($p)=>(int)$p['ready']===1))===$count){$startMs=pk_now_ms()+3000;pk_exec($db,"UPDATE pk_matches SET status='countdown',starts_at=?,starts_at_ms=? WHERE id=?",[(int)ceil($startMs/1000),$startMs,$id]);}
 }
 elseif($m['status']==='countdown'&&pk_now_ms()>=(int)$m['starts_at_ms'])pk_exec($db,"UPDATE pk_matches SET status='playing',game_started=1 WHERE id=?",[$id]);
 elseif($m['status']==='playing'){
  foreach($active as $p)if(!(int)$p['finished']&&$now-(int)$p['last_seen']>90)pk_exec($db,"UPDATE pk_members SET status='disconnected' WHERE match_id=? AND player_id=?",[$id,$p['player_id']]);
  $active=pk_active($db,$id);if(count($active)<2)pk_end($db,$id,'cancelled','player_disconnected',$now);
  elseif(count(array_filter($active,fn($p)=>(int)$p['finished']===1))===count($active))pk_finalize($db,$id,$now);
 }
 return pk_match($db,$id);
}
function pk_sweep(PDO $db,int $now): void {
 $expired=pk_all($db,"SELECT id FROM pk_matches WHERE (status='waiting' AND join_deadline<=?) OR (status='preparing' AND ready_deadline<=?) OR (status='countdown' AND starts_at<=?) OR (status='playing' AND EXISTS (SELECT 1 FROM pk_members p WHERE p.match_id=pk_matches.id AND p.status='active' AND p.finished=0 AND p.last_seen<?)) LIMIT 50",[$now,$now,$now-90,$now-90]);
 $attempts=pk_get($db,'SELECT 1 FROM pk_attempts WHERE until_time<=? LIMIT 1',[$now]);if(!$expired&&!$attempts)return;
 pk_tx($db);try{foreach($expired as $row)pk_advance($db,$row['id'],$now);if($attempts)pk_exec($db,'DELETE FROM pk_attempts WHERE until_time<=?',[$now]);pk_commit($db);}catch(Throwable $e){pk_rollback($db);throw $e;}
}
function pk_public_name(string $name,bool $hasAvatar,bool $mask): string { if(!$mask||$hasAvatar)return $name;if(preg_match('/^\X/u',$name,$m))return $m[0].'***';return '玩***'; }
function pk_avatar_path(string $id,bool $hasAvatar): string { $script=(string)($_SERVER['SCRIPT_NAME']??'/api/default.php');return $hasAvatar?$script.'?action=avatar&id='.rawurlencode($id):rtrim(dirname(dirname($script)),'/').'/default-avatar.svg'; }
function pk_public_players(PDO $db,array $rows): array {
 $mask=(pk_get($db,"SELECT v FROM config WHERE k='mask_no_avatar'")['v']??'1')==='1';$out=[];
 foreach($rows as $r){$id=(string)$r['player_id'];$has=(int)($r['has_avatar']??0)===1;$name=(string)(($r['nickname']??'')?:$id);$out[]=['player_id'=>$id,'nickname'=>pk_public_name($name,$has,$mask),'has_avatar'=>$has,'avatar_url'=>pk_avatar_path($id,$has),'bilibili_uid'=>$has?(string)($r['bilibili_uid']??''):'','region'=>(($r['region']??'')==='局域网'||empty($r['region']))?'未知地区':$r['region'],'is_host'=>(bool)($r['is_host']??false),'ready'=>(bool)($r['ready']??false),'score'=>(int)($r['score']??0),'finished'=>(bool)($r['finished']??false),'status'=>(string)($r['status']??'active')];}return $out;
}
function pk_view(PDO $db,array $m,array $self): array {
 $base=['match_id'=>$m['id'],'mode'=>$m['mode'],'status'=>$m['status'],'self_status'=>$self['status'],'server_time_ms'=>pk_now_ms(),'join_deadline'=>(int)$m['join_deadline'],'ready_deadline'=>$m['ready_deadline']!==null?(int)$m['ready_deadline']:null,'starts_at'=>$m['starts_at']!==null?(int)$m['starts_at']:null,'starts_at_ms'=>$m['starts_at_ms']!==null?(int)$m['starts_at_ms']:null,'ended_at'=>$m['ended_at']!==null?(int)$m['ended_at']:null,'end_reason'=>$m['end_reason']?:null,'song_id'=>$m['song_id']?:null,'song'=>$m['song_id']?pk_song($m['song_id']):null];
 if($self['status']!=='active')return $base+['players'=>[],'common_song_ids'=>[]];
 $rows=pk_all($db,"SELECT pm.player_id,pm.region,pm.ready,pm.score,pm.finished,pm.status,CASE WHEN LENGTH(p.avatar)>0 THEN 1 ELSE 0 END AS has_avatar,p.nickname,p.bilibili_uid,CASE WHEN pm.player_id=? THEN 1 ELSE 0 END AS is_host FROM pk_members pm LEFT JOIN players p ON p.id=pm.player_id WHERE pm.match_id=? AND pm.status='active' ORDER BY pm.score DESC,pm.joined_at,pm.player_id",[$m['host_player'],$m['id']]);
 $common=[];if($m['mode']==='room'&&$m['status']==='waiting'){ $active=pk_active($db,$m['id']);$sets=[];foreach($active as $p)$sets[]=json_decode((string)$p['song_ids'],true)?:[];if($sets){$common=array_values(array_intersect(...$sets));sort($common,SORT_STRING);} }
 $results=$m['status']==='completed'?pk_all($db,'SELECT player_id,score,rank,won FROM pk_results WHERE match_id=? ORDER BY rank,player_id',[$m['id']]):[];
 return $base+['players'=>pk_public_players($db,$rows),'common_song_ids'=>$common,'results'=>$results];
}
function pk_period(string $period): array { $now=new DateTimeImmutable('now',new DateTimeZone('Asia/Shanghai'));switch($period){case 'all':return [0,PHP_INT_MAX];case 'week':$start=$now->modify('monday this week')->setTime(0,0);break;case 'month':$start=$now->modify('first day of this month')->setTime(0,0);break;case 'quarter':$month=(int)$now->format('n');$start=$now->setDate((int)$now->format('Y'),(int)(floor(($month-1)/3)*3+1),1)->setTime(0,0);break;case 'year':$start=$now->setDate((int)$now->format('Y'),1,1)->setTime(0,0);break;default:pk_fail('无效的统计周期');}return [$start->getTimestamp(),time()+1]; }

try {
 $dir=getenv('JDTV_DATA_DIR')?:dirname(__DIR__,2).'/jdtv-data';$db=new PDO('sqlite:'.$dir.'/scores.sqlite');$db->setAttribute(PDO::ATTR_ERRMODE,PDO::ERRMODE_EXCEPTION);$db->exec('PRAGMA busy_timeout=5000; PRAGMA foreign_keys=ON');
 $apiKey=(string)($_SERVER['HTTP_X_API_KEY']??'');if($apiKey===''||strlen($apiKey)>256)pk_fail('API 密钥无效',401);$keyRow=pk_get($db,'SELECT id FROM api_keys WHERE key_hash=?',[hash('sha256',$apiKey)]);if(!$keyRow)pk_fail('API 密钥无效',401);
 if(!pk_get($db,"SELECT name FROM sqlite_master WHERE type='table' AND name='pk_schema'")){
  pk_tx($db);try{$db->exec("CREATE TABLE IF NOT EXISTS pk_matches(id TEXT PRIMARY KEY,mode TEXT NOT NULL,room_code TEXT UNIQUE,password_hash TEXT,host_player TEXT NOT NULL,song_id TEXT,status TEXT NOT NULL,created_at INTEGER NOT NULL,join_deadline INTEGER NOT NULL,ready_deadline INTEGER,starts_at INTEGER,starts_at_ms INTEGER,game_started INTEGER NOT NULL DEFAULT 0,ended_at INTEGER,end_reason TEXT);CREATE INDEX IF NOT EXISTS pk_waiting ON pk_matches(mode,status,join_deadline);CREATE TABLE IF NOT EXISTS pk_members(match_id TEXT NOT NULL,player_id TEXT NOT NULL,token_hash TEXT NOT NULL UNIQUE,status TEXT NOT NULL,ready INTEGER NOT NULL DEFAULT 0,score INTEGER NOT NULL DEFAULT 0,finished INTEGER NOT NULL DEFAULT 0,song_ids TEXT,region TEXT NOT NULL,ip TEXT NOT NULL,joined_at INTEGER NOT NULL,last_seen INTEGER NOT NULL,score_record_id INTEGER,PRIMARY KEY(match_id,player_id),FOREIGN KEY(match_id) REFERENCES pk_matches(id));CREATE INDEX IF NOT EXISTS pk_members_player ON pk_members(player_id,match_id);CREATE TABLE IF NOT EXISTS pk_results(match_id TEXT NOT NULL,player_id TEXT NOT NULL,score INTEGER NOT NULL,rank INTEGER NOT NULL,won INTEGER NOT NULL,player_count INTEGER NOT NULL,ended_at INTEGER NOT NULL,PRIMARY KEY(match_id,player_id));CREATE INDEX IF NOT EXISTS pk_results_period ON pk_results(ended_at,player_id);CREATE TABLE IF NOT EXISTS pk_attempts(attempt_key TEXT PRIMARY KEY,failures INTEGER NOT NULL,until_time INTEGER NOT NULL)");$columns=array_column($db->query('PRAGMA table_info(pk_matches)')->fetchAll(PDO::FETCH_ASSOC),'name');if(!in_array('starts_at_ms',$columns,true))$db->exec('ALTER TABLE pk_matches ADD COLUMN starts_at_ms INTEGER');if(!in_array('game_started',$columns,true))$db->exec('ALTER TABLE pk_matches ADD COLUMN game_started INTEGER NOT NULL DEFAULT 0');$db->exec('CREATE TABLE IF NOT EXISTS pk_schema(version INTEGER NOT NULL)');if(!$db->query('SELECT 1 FROM pk_schema LIMIT 1')->fetchColumn())$db->exec('INSERT INTO pk_schema(version) VALUES(2)');pk_commit($db);}catch(Throwable $e){pk_rollback($db);throw $e;}
 }
 $version=(int)($db->query('SELECT version FROM pk_schema LIMIT 1')->fetchColumn()?:0);if($version<2){pk_tx($db);try{$columns=array_column($db->query('PRAGMA table_info(pk_matches)')->fetchAll(PDO::FETCH_ASSOC),'name');if(!in_array('game_started',$columns,true))$db->exec('ALTER TABLE pk_matches ADD COLUMN game_started INTEGER NOT NULL DEFAULT 0');$db->exec('UPDATE pk_schema SET version=2');pk_commit($db);}catch(Throwable $e){pk_rollback($db);throw $e;}}
 $action=(string)($_GET['action']??'');$method=(string)($_SERVER['REQUEST_METHOD']??'GET');$getActions=['pk_list','pk_state','pk_stats','pk_history','pk_result'];if(!in_array($action,$getActions,true)&&$method!=='POST')pk_fail('请使用 POST',405);if(in_array($action,$getActions,true)&&$method!=='GET')pk_fail('请使用 GET',405);
 if($action==='pk_list'){ $flag=pk_get($db,"SELECT v FROM config WHERE k='pk_enabled'");if(!$flag||$flag['v']!=='1')pk_out(['error'=>'PK模式已关闭','code'=>'PK_DISABLED'],403); }
 if(in_array($action,['pk_create','pk_join','pk_start'],true))pk_require_open($db);
 if((int)($_SERVER['CONTENT_LENGTH']??0)>3*1024*1024)pk_fail('请求体过大',413);
 $input=$_POST;if(str_starts_with(strtolower((string)($_SERVER['CONTENT_TYPE']??'')),'application/json')){$input=json_decode((string)file_get_contents('php://input'),true);if(!is_array($input)||array_is_list($input))pk_fail('JSON 请求体必须为对象');}
 if($action==='password_mode'){
  if(!str_starts_with(strtolower((string)($_SERVER['CONTENT_TYPE']??'')),'application/json'))pk_fail('请使用 JSON 请求',415);
  $command=$input['command']??null;if(!is_string($command)||strlen($command)>128)pk_fail('口令错误',403);
  pk_tx($db);try{$pkCommand=(string)(pk_get($db,"SELECT v FROM config WHERE k='pk_mode_command'")['v']??'isddpkmode');
   $waitPrefix=(string)(pk_get($db,"SELECT v FROM config WHERE k='pk_wait_prefix'")['v']??'isddpk');if(!hash_equals($pkCommand,$command)&&$waitPrefix!==''&&str_starts_with($command,$waitPrefix)){$digits=substr($command,strlen($waitPrefix));if(!preg_match('/^[0-9]{1,3}$/D',$digits)||(int)$digits<10||(int)$digits>600)pk_fail('公开 PK 等待时间须在 10 到 600 秒之间',400);$wait=(int)$digits;pk_exec($db,"INSERT INTO config(k,v) VALUES('pk_open_wait_seconds',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v",[(string)$wait]);pk_commit($db);pk_out(['ok'=>true,'action'=>'set_pk_wait','seconds'=>$wait]);}
   foreach(['song'=>['song_top_prefix','isddtopm','home_limit'],'player'=>['player_top_prefix','isddtopp','player_limit'],'pk'=>['pk_top_prefix','isddtopk','pk_limit']] as $type=>$spec){$prefix=(string)(pk_get($db,"SELECT v FROM config WHERE k=?",[$spec[0]])['v']??$spec[1]);if(!hash_equals($pkCommand,$command)&&$prefix!==''&&str_starts_with($command,$prefix)){$digits=substr($command,strlen($prefix));if(!preg_match('/^[0-9]{1,3}$/D',$digits)||(int)$digits<1||(int)$digits>500)pk_fail('榜单数量须在 1 到 500 之间',400);$limit=(int)$digits;pk_exec($db,"INSERT INTO config(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v",[$spec[2],(string)$limit]);pk_commit($db);pk_out(['ok'=>true,'action'=>'set_rank_limit','board'=>$type,'limit'=>$limit]);}}
   if(!hash_equals($pkCommand,$command))pk_fail('口令错误',403);pk_commit($db);
  }catch(Throwable $e){pk_rollback($db);throw $e;}
  $mode=$input['mode']??'toggle';if(!is_string($mode)||!in_array($mode,['on','off','toggle'],true))pk_fail('mode 必须是 on、off 或 toggle',400);
  pk_tx($db);try{$current=(pk_get($db,"SELECT v FROM config WHERE k='pk_enabled'")['v']??'0')==='1';$enabled=$mode==='toggle'?!$current:$mode==='on';pk_exec($db,"INSERT INTO config(k,v) VALUES('pk_enabled',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v",[$enabled?'1':'0']);pk_commit($db);}catch(Throwable $e){pk_rollback($db);throw $e;}pk_out(['ok'=>true,'mode'=>$enabled?'on':'off']);
 }
 $now=time();
 if(in_array($action,['pk_create','pk_join'],true)){try{pk_exec($db,'UPDATE api_keys SET last_used=? WHERE id=? AND (last_used IS NULL OR last_used<?)',[$now,(int)$keyRow['id'],$now-60]);}catch(Throwable $ignored){}}
 if(in_array($action,['pk_list','pk_create','pk_join'],true))pk_sweep($db,$now);
 if($action==='pk_list'){
  $rows=pk_all($db,"SELECT m.id,m.song_id,m.host_player,m.join_deadline,(SELECT COUNT(*) FROM pk_members x WHERE x.match_id=m.id AND x.status='active') AS player_count,p.nickname,p.bilibili_uid,CASE WHEN LENGTH(p.avatar)>0 THEN 1 ELSE 0 END AS has_avatar,host.region FROM pk_matches m JOIN pk_members host ON host.match_id=m.id AND host.player_id=m.host_player LEFT JOIN players p ON p.id=m.host_player WHERE m.mode='open' AND m.status='waiting' AND m.join_deadline>? AND (SELECT COUNT(*) FROM pk_members x WHERE x.match_id=m.id AND x.status='active')<6 ORDER BY m.created_at DESC LIMIT 100",[$now]);
  $items=[];foreach($rows as $r){$host=pk_public_players($db,[['player_id'=>$r['host_player'],'nickname'=>$r['nickname'],'bilibili_uid'=>$r['bilibili_uid'],'has_avatar'=>$r['has_avatar'],'region'=>$r['region'],'is_host'=>1]])[0];$items[]=['match_id'=>$r['id'],'song_id'=>$r['song_id'],'song'=>pk_song($r['song_id']),'host'=>$host,'player_count'=>(int)$r['player_count'],'max_players'=>6,'join_deadline'=>(int)$r['join_deadline']];}pk_out(['server_time_ms'=>pk_now_ms(),'challenges'=>$items]);
 }
 if($action==='pk_stats'){
  $period=(string)($_GET['period']??'all');[$start,$end]=pk_period($period);$limit=max(1,min(100,(int)($_GET['limit']??50)));
  $rows=pk_all($db,"SELECT r.player_id,COUNT(*) AS matches,SUM(r.won) AS wins,SUM(r.score) AS total_score,ROUND(100.0*SUM(r.won)/COUNT(*),2) AS win_rate,p.nickname,p.bilibili_uid,CASE WHEN LENGTH(p.avatar)>0 THEN 1 ELSE 0 END AS has_avatar,COALESCE((SELECT region FROM pk_members pm JOIN pk_matches mx ON mx.id=pm.match_id WHERE pm.player_id=r.player_id AND mx.status='completed' ORDER BY mx.ended_at DESC LIMIT 1),'未知地区') AS region FROM pk_results r LEFT JOIN players p ON p.id=r.player_id WHERE r.ended_at>=? AND r.ended_at<? GROUP BY r.player_id,p.nickname,p.bilibili_uid ORDER BY wins DESC,win_rate DESC,total_score DESC,r.player_id ASC LIMIT ".$limit,[$start,$end]);
  $players=pk_public_players($db,$rows);foreach($players as $i=>&$p){$p['matches']=(int)$rows[$i]['matches'];$p['wins']=(int)$rows[$i]['wins'];$p['win_rate']=(float)$rows[$i]['win_rate'];$p['total_score']=(int)$rows[$i]['total_score'];unset($p['score'],$p['ready'],$p['finished'],$p['is_host'],$p['status']);}unset($p);pk_out(['period'=>$period,'players'=>$players]);
 }
 if($action==='pk_history'){
  $id=pk_text($_GET['player_id']??'',128,'玩家 ID');$limit=max(1,min(100,(int)($_GET['limit']??30)));$rows=pk_all($db,'SELECT r.match_id,m.mode,m.song_id,r.score,r.rank,r.won,r.player_count,r.ended_at FROM pk_results r JOIN pk_matches m ON m.id=r.match_id WHERE r.player_id=? ORDER BY r.ended_at DESC LIMIT '.$limit,[$id]);pk_out(['player_id'=>$id,'matches'=>$rows]);
 }
 if($action==='pk_result'){
  $id=pk_text($_GET['match_id']??'',32,'PK 编号');$m=pk_match($db,$id);if($m['status']!=='completed')pk_fail('PK 尚未正常结束',409);
  $rows=pk_all($db,"SELECT r.player_id,r.score,r.rank,r.won,pm.region,p.nickname,p.bilibili_uid,CASE WHEN LENGTH(p.avatar)>0 THEN 1 ELSE 0 END AS has_avatar,CASE WHEN r.player_id=? THEN 1 ELSE 0 END AS is_host FROM pk_results r JOIN pk_members pm ON pm.match_id=r.match_id AND pm.player_id=r.player_id LEFT JOIN players p ON p.id=r.player_id WHERE r.match_id=? ORDER BY r.rank,r.player_id",[$m['host_player'],$id]);$players=pk_public_players($db,$rows);foreach($players as $i=>&$p){$p['rank']=(int)$rows[$i]['rank'];$p['won']=(bool)$rows[$i]['won'];unset($p['ready'],$p['finished'],$p['status']);}unset($p);
  pk_out(['match_id'=>$id,'song_id'=>$m['song_id'],'song'=>pk_song($m['song_id']),'ended_at'=>(int)$m['ended_at'],'players'=>$players]);
 }
 if($action==='pk_create'){
  $mode=pk_text($input['mode']??'',10,'PK 模式');if(!in_array($mode,['open','room'],true))pk_fail('mode 必须是 open 或 room');$player=pk_text($input['player_id']??'',128,'玩家 ID');$song=$mode==='open'?pk_text($input['song_id']??'',128,'歌曲 ID'):null;if($song!==null)pk_song($song);
  $library=$mode==='room'?pk_library($input['song_ids']??null):null;$password=pk_text($input['password']??'',128,'房间密码',true);if($mode==='open'&&$password!=='')pk_fail('公开 PK 不支持房间密码');$hash=$password!==''?password_hash($password,PASSWORD_DEFAULT):null;
  $avatar=pk_image();$ip=substr((string)($_SERVER['REMOTE_ADDR']??''),0,64);$region=pk_region($db,$ip);$id=bin2hex(random_bytes(16));$token=bin2hex(random_bytes(32));$code=$mode==='room'?(string)random_int(100000,999999):null;
  pk_tx($db);try{pk_require_open($db);$now=time();pk_profile($db,$player,$input,$avatar);if($code!==null){for($i=0;$i<20;$i++){if(!pk_get($db,'SELECT 1 FROM pk_matches WHERE room_code=?',[$code]))break;$code=(string)random_int(100000,999999);}}pk_exec($db,"INSERT INTO pk_matches(id,mode,room_code,password_hash,host_player,song_id,status,created_at,join_deadline) VALUES(?,?,?,?,?,?,'waiting',?,?)",[$id,$mode,$code,$hash,$player,$song,$now,$now+($mode==='open'?max(10,min(600,(int)(pk_get($db,"SELECT v FROM config WHERE k='pk_open_wait_seconds'")['v']??60))):30)]);pk_exec($db,"INSERT INTO pk_members(match_id,player_id,token_hash,status,song_ids,region,ip,joined_at,last_seen) VALUES(?,?,?,'active',?,?,?,?,?)",[$id,$player,hash('sha256',$token),$library!==null?json_encode($library,JSON_UNESCAPED_UNICODE):null,$region,$ip,$now,$now]);$view=pk_view($db,pk_match($db,$id),pk_auth_created($db,$id,$player));pk_commit($db);}catch(Throwable $e){pk_rollback($db);throw $e;}pk_out(['participant_token'=>$token,'room_code'=>$code,'pk'=>$view],201);
 }
 if($action==='pk_join'){
  $player=pk_text($input['player_id']??'',128,'玩家 ID');$id=(string)($input['match_id']??'');$code=trim((string)($input['room_code']??''));if($code!==''){if(!preg_match('/^[0-9]{6}$/',$code))pk_fail('房间号无效');$found=pk_get($db,'SELECT id FROM pk_matches WHERE room_code=?',[$code]);if(!$found)pk_fail('房间不存在或已结束',404);$id=$found['id'];}
  $m=pk_match($db,$id);if($m['mode']==='room'&&$code==='')pk_fail('请使用房间号加入');$pass=pk_text($input['password']??'',128,'房间密码',true);$ip=substr((string)($_SERVER['REMOTE_ADDR']??''),0,64);
  if($m['password_hash']){$attempt=hash('sha256',$ip.'|'.$id);$a=pk_get($db,'SELECT failures,until_time FROM pk_attempts WHERE attempt_key=?',[$attempt]);if($a&&(int)$a['failures']>=5&&(int)$a['until_time']>$now)pk_fail('密码尝试过多，请稍后再试',429);if($a&&(int)$a['until_time']<=$now){pk_exec($db,'DELETE FROM pk_attempts WHERE attempt_key=?',[$attempt]);$a=null;}if(!password_verify($pass,$m['password_hash'])){$fail=$a?(int)$a['failures']+1:1;pk_exec($db,'INSERT OR REPLACE INTO pk_attempts(attempt_key,failures,until_time) VALUES(?,?,?)',[$attempt,$fail,$now+900]);pk_fail('房间密码错误',403);}pk_exec($db,'DELETE FROM pk_attempts WHERE attempt_key=?',[$attempt]);}
  $library=$m['mode']==='room'?pk_library($input['song_ids']??null):null;$avatar=pk_image();$region=pk_region($db,$ip);$token=bin2hex(random_bytes(32));
  pk_tx($db);try{pk_require_open($db);$now=time();$m=pk_advance($db,$id,$now);if($m['status']!=='waiting'||$now>=(int)$m['join_deadline'])pk_fail('PK 已停止接受加入',409);$active=pk_active($db,$id);if(count($active)>=6)pk_fail('PK 已满员',409);$old=pk_get($db,'SELECT status FROM pk_members WHERE match_id=? AND player_id=?',[$id,$player]);if($old&&$old['status']==='active')pk_fail('玩家已经加入此 PK',409);if($old&&$old['status']==='kicked')pk_fail('该玩家已被房主移出',403);pk_profile($db,$player,$input,$avatar);$encoded=$library!==null?json_encode($library,JSON_UNESCAPED_UNICODE):null;if($old)pk_exec($db,"UPDATE pk_members SET token_hash=?,status='active',ready=0,score=0,finished=0,song_ids=?,region=?,ip=?,joined_at=?,last_seen=?,score_record_id=NULL WHERE match_id=? AND player_id=?",[hash('sha256',$token),$encoded,$region,$ip,$now,$now,$id,$player]);else pk_exec($db,"INSERT INTO pk_members(match_id,player_id,token_hash,status,song_ids,region,ip,joined_at,last_seen) VALUES(?,?,?,'active',?,?,?,?,?)",[$id,$player,hash('sha256',$token),$encoded,$region,$ip,$now,$now]);if($m['mode']==='room'&&$m['song_id']&&!in_array($m['song_id'],$library,true))pk_exec($db,'UPDATE pk_matches SET song_id=NULL WHERE id=?',[$id]);$m=pk_match($db,$id);if(count(pk_active($db,$id))===6&&!empty($m['song_id']))pk_prepare($db,$id,$now);$m=pk_match($db,$id);$view=pk_view($db,$m,pk_auth_created($db,$id,$player));pk_commit($db);}catch(Throwable $e){pk_rollback($db);throw $e;}pk_out(['participant_token'=>$token,'pk'=>$view]);
 }
 if(!in_array($action,['pk_state','pk_library','pk_select','pk_start','pk_ready','pk_score','pk_finish','pk_kick','pk_leave'],true))pk_fail('未知 PK 操作',404);
 $id=pk_text($action==='pk_state'?($_GET['match_id']??''):($input['match_id']??''),32,'PK 编号');pk_match($db,$id);$me=pk_auth_member($db,$id);
 pk_tx($db);try{
  if($action==='pk_start')pk_require_open($db);$now=time();$m=pk_advance($db,$id,$now);$me=pk_auth_member($db,$id);
  if($action==='pk_state'){if($me['status']==='active')pk_exec($db,'UPDATE pk_members SET last_seen=? WHERE match_id=? AND player_id=?',[$now,$id,$me['player_id']]);$view=pk_view($db,$m,$me);pk_commit($db);pk_out(['pk'=>$view]);}
  if($action==='pk_finish'&&(int)$me['finished']===1){$view=pk_view($db,$m,$me);pk_commit($db);pk_out(['pk'=>$view]);}
  $lateFinish=$action==='pk_finish'&&(int)$m['game_started']===1&&in_array($m['status'],['playing','completed','cancelled'],true);
  if($me['status']!=='active'&&!$lateFinish)pk_fail('你已不在此 PK 中',403);
  if($action==='pk_library'){
   if($m['mode']!=='room'||$m['status']!=='waiting')pk_fail('当前不能更新歌曲库',409);$library=pk_library($input['song_ids']??null);pk_exec($db,'UPDATE pk_members SET song_ids=?,last_seen=? WHERE match_id=? AND player_id=?',[json_encode($library,JSON_UNESCAPED_UNICODE),$now,$id,$me['player_id']]);if($m['song_id']&&!in_array($m['song_id'],$library,true))pk_exec($db,'UPDATE pk_matches SET song_id=NULL WHERE id=?',[$id]);
  }elseif($action==='pk_select'){
   if($m['mode']!=='room'||$m['status']!=='waiting')pk_fail('当前不能选择歌曲',409);if($me['player_id']!==$m['host_player'])pk_fail('只有房主可以选歌',403);$song=pk_text($input['song_id']??'',128,'歌曲 ID');pk_song($song);foreach(pk_active($db,$id) as $p){$lib=json_decode((string)$p['song_ids'],true)?:[];if(!in_array($song,$lib,true))pk_fail('该歌曲不是所有玩家共同拥有的歌曲',409);}pk_exec($db,'UPDATE pk_matches SET song_id=? WHERE id=?',[$song,$id]);if(count(pk_active($db,$id))===6)pk_prepare($db,$id,$now);
  }elseif($action==='pk_start'){
   if($me['player_id']!==$m['host_player'])pk_fail('只有发起人可以开始',403);if($m['status']!=='waiting')pk_fail('当前不能开始',409);if(empty($m['song_id']))pk_fail('请先选择歌曲',409);if(count(pk_active($db,$id))<2)pk_fail('至少需要两位玩家',409);pk_prepare($db,$id,$now);
  }elseif($action==='pk_ready'){
   if($m['status']!=='preparing')pk_fail('当前不在准备阶段',409);pk_exec($db,'UPDATE pk_members SET ready=1,last_seen=? WHERE match_id=? AND player_id=?',[$now,$id,$me['player_id']]);pk_advance($db,$id,$now);
  }elseif($action==='pk_score'||$action==='pk_finish'){
   if($m['status']!=='playing'&&!$lateFinish)pk_fail('PK 尚未开始或已经结束',409);if((int)$me['finished']===1)pk_fail('玩家已经结束比赛',409);$score=(string)($input['score']??'');if(!preg_match('/^\d{1,9}$/',$score))pk_fail('分数必须是 0 至 999999999 的整数');$score=(int)$score;if($score<(int)$me['score'])pk_fail('分数不能低于已上传的当前分数',409);
   if($action==='pk_score')pk_exec($db,'UPDATE pk_members SET score=?,last_seen=? WHERE match_id=? AND player_id=?',[$score,$now,$id,$me['player_id']]);
   else {pk_exec($db,'INSERT INTO scores(song,player,score,created,ip,region) VALUES(?,?,?,?,?,?)',[$m['song_id'],$me['player_id'],$score,$now,$me['ip'],$me['region']]);$record=(int)$db->lastInsertId();pk_exec($db,'UPDATE pk_members SET score=?,finished=1,last_seen=?,score_record_id=? WHERE match_id=? AND player_id=?',[$score,$now,$record,$id,$me['player_id']]);if($m['status']==='playing')pk_advance($db,$id,$now);}
  }elseif($action==='pk_kick'){
   if($m['mode']!=='room'||$me['player_id']!==$m['host_player'])pk_fail('只有房主可以踢人',403);if(!in_array($m['status'],['waiting','preparing','countdown','playing'],true))pk_fail('PK 已结束，不能踢人',409);$target=pk_text($input['player_id']??'',128,'玩家 ID');if($target===$me['player_id'])pk_fail('房主不能踢出自己');$other=pk_get($db,"SELECT * FROM pk_members WHERE match_id=? AND player_id=? AND status='active'",[$id,$target]);if(!$other)pk_fail('玩家不在房间内',404);pk_exec($db,"UPDATE pk_members SET status='kicked',song_ids=NULL WHERE match_id=? AND player_id=?",[$id,$target]);if($m['status']!=='waiting'&&count(pk_active($db,$id))<2)pk_end($db,$id,'cancelled','not_enough_players',$now);else pk_advance($db,$id,$now);
  }elseif($action==='pk_leave'){
   if(!in_array($m['status'],['waiting','preparing','countdown','playing'],true))pk_fail('PK 已结束',409);pk_exec($db,"UPDATE pk_members SET status='left',song_ids=NULL WHERE match_id=? AND player_id=?",[$id,$me['player_id']]);if($me['player_id']===$m['host_player'])pk_end($db,$id,'cancelled','host_left',$now);elseif($m['status']!=='waiting'&&count(pk_active($db,$id))<2)pk_end($db,$id,'cancelled','not_enough_players',$now);else pk_advance($db,$id,$now);
  }
  $m=pk_match($db,$id);$me=pk_auth_created($db,$id,$me['player_id']);$view=pk_view($db,$m,$me);pk_commit($db);pk_out($action==='pk_start'?['ok'=>true,'pk'=>$view]:['pk'=>$view]);
 }catch(Throwable $e){pk_rollback($db);throw $e;}
}catch(PKError $e){pk_out(['error'=>$e->getMessage()],$e->status);}catch(Throwable $e){error_log('PK API: '.$e->getMessage());pk_out(['error'=>'PK 服务暂时不可用，请稍后重试'],500);}

function pk_auth_created(PDO $db,string $id,string $player): array { $m=pk_get($db,'SELECT * FROM pk_members WHERE match_id=? AND player_id=?',[$id,$player]);if(!$m)pk_fail('参赛记录不存在',404);return $m; }
