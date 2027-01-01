<?php
/**
 * 房间玩法 2.0 信令 / 房态 / 小数据中继 API。
 * ★与旧 room.php（服务器集中算分）完全独立：新表前缀 r2_*，新 action 前缀 room2_*。
 * 服务器职责（定稿）：信令、房态权威副本、对时、小数据中继（分数/拍号/聊天/打洞地址交换）、
 * 房主转移、打洞失败兜底。★不传歌曲文件——歌数据走 TV↔TV 点对点，绝不落本服务器。
 * 每条消息带 seq 序号，客户端据此去重/排序。
 */
declare(strict_types=1);
date_default_timezone_set('Asia/Shanghai');
header('Content-Type: application/json; charset=utf-8');header('Cache-Control: no-store');header('X-Content-Type-Options: nosniff');
class Room2Error extends RuntimeException {public string $roomCode;public int $status;function __construct($m,$c,$s){parent::__construct($m);$this->roomCode=$c;$this->status=$s;}}
function fail2($m,$c='BAD_REQUEST',$s=400){throw new Room2Error($m,$c,$s);}
function out2($v,$s=200){http_response_code($s);echo json_encode($v,JSON_UNESCAPED_UNICODE|JSON_UNESCAPED_SLASHES|JSON_INVALID_UTF8_SUBSTITUTE);exit;}
function q2($db,$sql,$args=[]){$st=$db->prepare($sql);$st->execute($args);return $st;}
function one2($db,$sql,$args=[]){return q2($db,$sql,$args)->fetch(PDO::FETCH_ASSOC)?:null;}
function ms2(){return (int)round(microtime(true)*1000);}
function txt2($v,$max=256,$empty=false){if(!is_string($v)&&!is_numeric($v))fail2('参数无效');$v=trim((string)$v);if((!$empty&&$v==='')||strlen($v)>$max||!preg_match('//u',$v)||preg_match('/[\x00-\x1f\x7f]/',$v))fail2('参数无效');return $v;}
function songs2($v){if(is_string($v))$v=json_decode($v,true);if(!is_array($v)||!array_is_list($v)||count($v)>5000)fail2('歌曲列表无效');$v=array_map(fn($x)=>txt2($x,128),$v);return array_values(array_unique($v));}
function cfg2($db,$key,$default=''){return (string)(one2($db,'SELECT v FROM config WHERE k=?',[$key])['v']??$default);}
function room2idle($db){return max(1,min(1440,(int)cfg2($db,'room_idle_minutes','5')))*60000;}
function pubip2($db){ // 服务器看到的客户端公网出口（用于打洞兜底/地区）
 $ip=(string)($_SERVER['REMOTE_ADDR']??'');
 if(!filter_var($ip,FILTER_VALIDATE_IP))return '未知地区';
 $local=!filter_var($ip,FILTER_VALIDATE_IP,FILTER_FLAG_NO_PRIV_RANGE|FILTER_FLAG_NO_RES_RANGE);
 $key=$local?'__server_egress__':$ip;
 $c=one2($db,'SELECT region FROM ipgeo WHERE ip=? AND expires>?',[$key,time()]);
 if($c)return $c['region'];
 $url='https://ipwho.is/'.($local?'':rawurlencode($ip)).'?lang=zh-CN&fields=success,country,region';
 $d=@file_get_contents($url,false,stream_context_create(['http'=>['timeout'=>2]]));
 $j=json_decode((string)$d,true);
 $country=trim((string)($j['country']??''));$area=trim((string)($j['region']??''));
 $r=!empty($j['success'])?($country==='中国'||$country==='China'?$area:implode(' · ',array_filter([$country,$area]))):'';
 $r=$r?:'未知地区';
 q2($db,'INSERT OR REPLACE INTO ipgeo(ip,region,expires) VALUES(?,?,?)',[$key,$r,time()+($r==='未知地区'?300:($local?3600:2592000))]);
 return $r;
}
function maxPlayers2($db){return max(2,min(16,(int)cfg2($db,'room2_max_players','6')));}
function intersection2($db,$roomId){
 // 歌曲存在独立 r2_songs 表，不在 r2_members.songs（无此列）。
 // 先取所有 active 成员，逐个取其歌曲做交集；某成员一首都没有则交集为空（缺一不可）。
 $pids=q2($db,"SELECT pid FROM r2_members WHERE room_id=? AND state='active'",[$roomId])->fetchAll(PDO::FETCH_COLUMN);
 $set=null;
 foreach($pids as $pid){
  $s=q2($db,'SELECT song_id FROM r2_songs WHERE room_id=? AND pid=?',[$roomId,$pid])->fetchAll(PDO::FETCH_COLUMN);
  $s=array_values(array_map('strval',$s));
  $set=$set===null?$s:array_values(array_intersect($set,$s));
 }
 return $set??[];
}
function activeCount2($db,$roomId){return (int)one2($db,"SELECT COUNT(*) n FROM r2_members WHERE room_id=? AND state='active'",[$roomId])['n'];}
/** 广播一条消息（单调递增 seq），返回 seq。type: sys/chat/signal/score/beat/time/song */
function post2($db,$roomId,$fromPid,$type,$payload){
 $seq=(int)(one2($db,'SELECT COALESCE(MAX(seq),0)+1 n FROM r2_msg WHERE room_id=?',[$roomId])['n']);
 q2($db,'INSERT INTO r2_msg(room_id,seq,from_pid,type,payload,created_ms) VALUES(?,?,?,?,?,?)',[$roomId,$seq,$fromPid,$type,json_encode($payload,JSON_UNESCAPED_UNICODE|JSON_UNESCAPED_SLASHES),ms2()]);
 return $seq;
}
/** ★23:20 掉线自动清理：心跳超时的普通成员自动置 left + 广播 member_left，
 *  解决"连通性差/被卡出房间但名字还留在房内"。房主的超时由 maybeTransfer2 处理，这里只清理非房主。
 *  超时阈值 room2_member_timeout_ms 默认 12000ms（比房主转移30s短，掉线成员更快消失）。 */
function sweepOffline2($db,$room,$now){
 if($room['status']==='dissolved')return;
 $timeout=(int)cfg2($db,'room2_member_timeout_ms','12000');
 $stale=q2($db,"SELECT pid FROM r2_members WHERE room_id=? AND state='active' AND is_host=0 AND last_seen_ms<?",[$room['id'],$now-$timeout])->fetchAll(PDO::FETCH_COLUMN);
 foreach($stale as $pid){
  q2($db,"UPDATE r2_members SET state='left',ready=0 WHERE room_id=? AND pid=?",[$room['id'],$pid]);
  post2($db,$room['id'],$pid,'sys',['kind'=>'member_left','pid'=>$pid,'reason'=>'heartbeat_timeout']);
 }
}
/** 房主转移：房主心跳超时 → 随机挑一存活成员接任；仅剩1人则解散。返回是否解散。 */
function maybeTransfer2($db,$room,$now){
 $timeout=(int)cfg2($db,'room2_host_timeout_ms','30000');
 $host=one2($db,"SELECT * FROM r2_members WHERE room_id=? AND is_host=1 AND state='active'",[$room['id']]);
 $hostAlive=$host && ($now-(int)$host['last_seen_ms'])<$timeout;
 if($hostAlive)return false;
 $alive=q2($db,"SELECT * FROM r2_members WHERE room_id=? AND state='active' AND is_host=0 ORDER BY last_seen_ms DESC",[$room['id']])->fetchAll(PDO::FETCH_ASSOC);
 if(count($alive)===0){ // 无人接任 → 解散
  q2($db,"UPDATE r2_rooms SET status='dissolved',dissolved_ms=? WHERE id=?",[$now,$room['id']]);
  return true;
 }
 $pick=$alive[random_int(0,count($alive)-1)];
 q2($db,'UPDATE r2_members SET is_host=0 WHERE room_id=?',[$room['id']]);
 q2($db,'UPDATE r2_members SET is_host=1 WHERE room_id=? AND pid=?',[$room['id'],$pick['pid']]);
 q2($db,'UPDATE r2_rooms SET host_pid=? WHERE id=?',[$pick['pid'],$room['id']]);
 post2($db,$room['id'],'sys','sys',['kind'=>'host_transfer','new_host'=>$pick['pid'],'reason'=>'host_timeout']);
 return false;
}
function view2($db,$room,$self,$now){
 $members=q2($db,"SELECT pid,nickname,card_id,region,pub_ip,pub_port,is_host,ready,coach,score,grade,last_seen_ms,joined_ms FROM r2_members WHERE room_id=? AND state='active' ORDER BY is_host DESC,joined_ms",[$room['id']])->fetchAll(PDO::FETCH_ASSOC);
 $timeout=(int)cfg2($db,'room2_host_timeout_ms','30000');
 $out=[];foreach($members as $m){
  $m['online']=(bool)(($now-(int)$m['last_seen_ms'])<$timeout);
  $m['is_host']=(bool)$m['is_host'];$m['ready']=(bool)$m['ready'];$m['coach']=(int)$m['coach'];
  $m['score']=(int)$m['score'];$m['last_seen_ms']=(int)$m['last_seen_ms'];$m['joined_ms']=(int)$m['joined_ms'];
  // 该成员的本地歌曲 ID 清单（发歌页持有矩阵数据源）
  $songsRows=q2($db,'SELECT song_id FROM r2_songs WHERE room_id=? AND pid=?',[$room['id'],$m['pid']])->fetchAll(PDO::FETCH_COLUMN);
  $m['songs']=array_values(array_map('strval',$songsRows));
  $out[]=$m;
 }
 $maxSeq=(int)one2($db,'SELECT COALESCE(MAX(seq),0) n FROM r2_msg WHERE room_id=?',[$room['id']])['n'];
 return [
  'room_id'=>$room['id'],'room_code'=>$room['code'],'status'=>$room['status'],
  'is_host'=>(bool)$self['is_host'],'host_pid'=>$room['host_pid'],
  'members'=>$out,'intersection'=>intersection2($db,$room['id']),
  'active_song_id'=>$room['active_song_id'],'round_id'=>$room['round_id'],
  'start_at_ms'=>$room['start_at_ms']!==null?(int)$room['start_at_ms']:null,
  'server_time_ms'=>$now,'max_seq'=>$maxSeq,'max_players'=>maxPlayers2($db)
 ];
}

try{
 $dir=getenv('JDTV_DATA_DIR')?:dirname(__DIR__,2).'/jdtv-data';
 $db=new PDO('sqlite:'.$dir.'/scores.sqlite');$db->setAttribute(PDO::ATTR_ERRMODE,PDO::ERRMODE_EXCEPTION);
 $db->exec('PRAGMA busy_timeout=5000;PRAGMA foreign_keys=ON');
 $key=(string)($_SERVER['HTTP_X_API_KEY']??'');
 if($key===''||strlen($key)>256||!one2($db,'SELECT id FROM api_keys WHERE key_hash=?',[hash('sha256',$key)]))fail2('API 密钥无效','INVALID_API_KEY',401);
 $db->exec("CREATE TABLE IF NOT EXISTS r2_rooms(id TEXT PRIMARY KEY,code TEXT NOT NULL,host_pid TEXT NOT NULL,status TEXT NOT NULL,active_song_id TEXT,round_id TEXT,start_at_ms INTEGER,created_ms INTEGER NOT NULL,last_activity_ms INTEGER NOT NULL,dissolved_ms INTEGER);CREATE UNIQUE INDEX IF NOT EXISTS r2_live_code ON r2_rooms(code) WHERE status!='dissolved';CREATE TABLE IF NOT EXISTS r2_members(room_id TEXT NOT NULL,pid TEXT NOT NULL,token_hash TEXT NOT NULL UNIQUE,nickname TEXT NOT NULL,card_id TEXT,region TEXT,pub_ip TEXT,pub_port INTEGER,is_host INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'active',ready INTEGER NOT NULL DEFAULT 0,coach INTEGER NOT NULL DEFAULT -1,score INTEGER NOT NULL DEFAULT 0,grade TEXT,last_seen_ms INTEGER NOT NULL,joined_ms INTEGER NOT NULL,PRIMARY KEY(room_id,pid));CREATE INDEX IF NOT EXISTS r2_member_active ON r2_members(room_id,state);CREATE TABLE IF NOT EXISTS r2_msg(room_id TEXT NOT NULL,seq INTEGER NOT NULL,from_pid TEXT NOT NULL,type TEXT NOT NULL,payload TEXT NOT NULL,created_ms INTEGER NOT NULL,PRIMARY KEY(room_id,seq));CREATE INDEX IF NOT EXISTS r2_msg_room_seq ON r2_msg(room_id,seq);CREATE TABLE IF NOT EXISTS r2_songs(room_id TEXT NOT NULL,pid TEXT NOT NULL,song_id TEXT NOT NULL,PRIMARY KEY(room_id,pid,song_id));CREATE TABLE IF NOT EXISTS r2_result(room_id TEXT NOT NULL,round_id TEXT NOT NULL,pid TEXT NOT NULL,score INTEGER NOT NULL DEFAULT 0,grade TEXT,rank INTEGER NOT NULL DEFAULT 0,finished_ms INTEGER NOT NULL,PRIMARY KEY(room_id,round_id,pid));");
 // ★1.0008 房间选角名牌：老库补 coach 列（认领的人物卡位置，-1=未认领）
 $cols=array_column($db->query('PRAGMA table_info(r2_members)')->fetchAll(PDO::FETCH_ASSOC),'name');
 if(!in_array('coach',$cols,true))$db->exec('ALTER TABLE r2_members ADD COLUMN coach INTEGER NOT NULL DEFAULT -1');
 $action=(string)($_GET['action']??'');
 $method=(string)($_SERVER['REQUEST_METHOD']??'GET');
 $getActions=['room2_state','room2_msgs'];
 if((in_array($action,$getActions,true)?'GET':'POST')!==$method)fail2('请求方法不正确','METHOD_NOT_ALLOWED',405);
 if((int)($_SERVER['CONTENT_LENGTH']??0)>8*1024*1024)fail2('请求体过大','REQUEST_TOO_LARGE',413);
 $input=$_POST;
 if(str_starts_with(strtolower((string)($_SERVER['CONTENT_TYPE']??'')),'application/json')){
  $input=json_decode((string)file_get_contents('php://input'),true);
  if(!is_array($input)||array_is_list($input))fail2('JSON 请求体必须为对象');
 }
 $now=ms2();

 // ===== 建房 / 进房（无需房间 token，仅需 API key）=====
 if(in_array($action,['room2_create','room2_join'],true)){
  $pid=txt2($input['pid']??'',64);
  $nick=txt2($input['nickname']??'',64);
  $card=txt2($input['card_id']??'',64,true);
  $songs=songs2($input['songs']??null);
  $pubIp=txt2($input['pub_ip']??'',64,true);
  $pubPort=(int)($input['pub_port']??0);
  $region=pubip2($db);
  $db->exec('BEGIN IMMEDIATE');
  if($action==='room2_create'){
   // 清理长期空闲房
   q2($db,"UPDATE r2_rooms SET status='dissolved',dissolved_ms=? WHERE status IN ('waiting','selecting','playing','settling') AND last_activity_ms<=?",[$now,$now-room2idle($db)]);
   $code=null;
   for($i=0;$i<200;$i++){$c=sprintf('%06d',random_int(0,999999));if(!one2($db,"SELECT id FROM r2_rooms WHERE code=? AND status!='dissolved'",[$c])){$code=$c;break;}}
   if($code===null)fail2('暂无可用房间号','ROOM_CAPACITY',503);
   $id=bin2hex(random_bytes(16));
   $db->exec('COMMIT');$db->exec('BEGIN IMMEDIATE');
   q2($db,"INSERT INTO r2_rooms(id,code,host_pid,status,created_ms,last_activity_ms) VALUES(?,?,?,'waiting',?,?)",[$id,$code,$pid,$now,$now]);
   $isHost=1;
  }else{
   $code=txt2($input['code']??'',8);
   if(preg_match('/^R([0-9]{6})$/i',$code,$m))$code=$m[1];
   if(!preg_match('/^[0-9]{6}$/D',$code))fail2('房间号无效','ROOM_NOT_FOUND',404);
   $room=one2($db,"SELECT * FROM r2_rooms WHERE code=? ORDER BY CASE WHEN status='dissolved' THEN 1 ELSE 0 END,dissolved_ms DESC LIMIT 1",[$code]);
   if(!$room)fail2('房间不存在','ROOM_NOT_FOUND',404);
   if(in_array($room['status'],['playing','settling'],true))fail2('房间已开局','ROOM_IN_GAME',409);
   if($room['status']==='dissolved')fail2('房间已解散','ROOM_DISSOLVED',410);
   if(activeCount2($db,$room['id'])>=maxPlayers2($db))fail2('房间已满','ROOM_FULL',409);
   $old=one2($db,'SELECT state FROM r2_members WHERE room_id=? AND pid=?',[$room['id'],$pid]);
   if($old&&$old['state']==='active')fail2('玩家已经加入','ALREADY_JOINED',409);
   $id=$room['id'];$isHost=0;
  }
  $token=bin2hex(random_bytes(32));
  q2($db,"INSERT INTO r2_members(room_id,pid,token_hash,nickname,card_id,region,pub_ip,pub_port,is_host,state,last_seen_ms,joined_ms) VALUES(?,?,?,?,?,?,?,?,?,'active',?,?) ON CONFLICT(room_id,pid) DO UPDATE SET token_hash=excluded.token_hash,nickname=excluded.nickname,card_id=excluded.card_id,region=excluded.region,pub_ip=excluded.pub_ip,pub_port=excluded.pub_port,is_host=excluded.is_host,state='active',ready=0,score=0,grade=NULL,last_seen_ms=excluded.last_seen_ms,joined_ms=excluded.joined_ms",[$id,$pid,hash('sha256',$token),$nick,$card,$region,$pubIp,$pubPort,$isHost,$now,$now]);
  // 曲库清单：全量替换
  q2($db,'DELETE FROM r2_songs WHERE room_id=? AND pid=?',[$id,$pid]);
  $ins=$db->prepare('INSERT INTO r2_songs(room_id,pid,song_id) VALUES(?,?,?)');
  foreach($songs as $s)$ins->execute([$id,$pid,$s]);
  q2($db,'UPDATE r2_rooms SET last_activity_ms=? WHERE id=?',[$now,$id]);
  post2($db,$id,$pid,'sys',['kind'=>($action==='room2_create'?'room_created':'member_joined'),'pid'=>$pid,'nickname'=>$nick]);
  $room=one2($db,'SELECT * FROM r2_rooms WHERE id=?',[$id]);
  $self=one2($db,'SELECT * FROM r2_members WHERE room_id=? AND pid=?',[$id,$pid]);
  $view=view2($db,$room,$self,$now);
  $db->exec('COMMIT');
  out2(['participant_token'=>$token,'room'=>$view],$action==='room2_create'?201:200);
 }

 // ===== 以下均需 X-Room-Token =====
 $token=(string)($_SERVER['HTTP_X_ROOM_TOKEN']??'');
 if(!preg_match('/^[a-f0-9]{64}$/D',$token))fail2('参赛凭证无效','INVALID_TOKEN',401);
 $self=one2($db,'SELECT * FROM r2_members WHERE token_hash=?',[hash('sha256',$token)]);
 if(!$self)fail2('参赛凭证无效','INVALID_TOKEN',403);
 $id=$self['room_id'];
 $db->exec('BEGIN IMMEDIATE');
 $self=one2($db,'SELECT * FROM r2_members WHERE token_hash=? AND room_id=?',[hash('sha256',$token),$id]);
 if(!$self||$self['state']!=='active')fail2('已退出房间','NOT_IN_ROOM',403);
 $room=one2($db,'SELECT * FROM r2_rooms WHERE id=?',[$id]);
 if(!$room)fail2('房间不存在','ROOM_NOT_FOUND',404);
 maybeTransfer2($db,$room,$now);
 $room=one2($db,'SELECT * FROM r2_rooms WHERE id=?',[$id]);
 sweepOffline2($db,$room,$now); // ★23:20 掉线成员自动清理(心跳超时→left+广播member_left)

 if($action==='room2_state'){
  $view=view2($db,$room,$self,$now);$db->exec('COMMIT');out2(['room'=>$view,'server_time_ms'=>$now]);
 }

 elseif($action==='room2_heartbeat'){
  $pubIp=txt2($input['pub_ip']??'',64,true);$pubPort=(int)($input['pub_port']??0);
  q2($db,'UPDATE r2_members SET last_seen_ms=?,pub_ip=?,pub_port=? WHERE room_id=? AND pid=?',[$now,$pubIp,$pubPort,$id,$self['pid']]);
  q2($db,'UPDATE r2_rooms SET last_activity_ms=? WHERE id=?',[$now,$id]);
  $view=view2($db,$room,$self,$now);$db->exec('COMMIT');out2(['ok'=>true,'room'=>$view,'server_time_ms'=>$now]);
 }

 elseif($action==='room2_songs'){
  $songs=songs2($input['songs']??null);
  q2($db,'DELETE FROM r2_songs WHERE room_id=? AND pid=?',[$id,$self['pid']]);
  $ins=q2($db,'INSERT INTO r2_songs(room_id,pid,song_id) VALUES(?,?,?)');
  foreach($songs as $s)$ins->execute([$id,$self['pid'],$s]);
  q2($db,'UPDATE r2_rooms SET last_activity_ms=? WHERE id=?',[$now,$id]);
  post2($db,$id,$self['pid'],'sys',['kind'=>'songs_updated','pid'=>$self['pid']]);
  $db->exec('COMMIT');out2(['ok'=>true,'intersection'=>intersection2($db,$id)]);
 }

 elseif($action==='room2_select_song'){
  // 房主选歌：歌曲必须在全员交集内（游戏选歌唯一数据源＝全员共有）
  if(!$self['is_host'])fail2('只有房主可以选歌','NOT_HOST',403);
  if(!in_array($room['status'],['waiting','selecting','settling','completed'],true))fail2('当前不能选歌','INVALID_STATE',409);
  $song=txt2($input['song_id']??'',128);
  $inter=intersection2($db,$id);
  if(!in_array($song,$inter,true))fail2('歌曲不在全员交集中','SONG_NOT_SHARED',409);
  $rid=bin2hex(random_bytes(16));
  q2($db,"UPDATE r2_rooms SET status='selecting',active_song_id=?,round_id=?,start_at_ms=NULL WHERE id=?",[$song,$rid,$id]);
  q2($db,"UPDATE r2_members SET score=0,grade=NULL,ready=0 WHERE room_id=?",[$id]);
  q2($db,'DELETE FROM r2_result WHERE room_id=? AND round_id=?',[$id,$rid]);
  post2($db,$id,$self['pid'],'sys',['kind'=>'song_selected','song_id'=>$song,'round_id'=>$rid]);
  $db->exec('COMMIT');out2(['ok'=>true,'round_id'=>$rid,'song_id'=>$song]);
 }

 elseif($action==='room2_begin'){
  // 房主点开始 → 广播统一开跳时刻（各端据此对时后同时开跳）。对时在各端本地按 server_time_ms 完成。
  if(!$self['is_host'])fail2('只有房主可以开始','NOT_HOST',403);
  if($room['status']!=='selecting')fail2('当前不能开始','INVALID_STATE',409);
  $startAt=$now+(int)cfg2($db,'room2_countdown_ms','5000'); // ★22:35 倒计时5秒
  q2($db,"UPDATE r2_rooms SET status='countdown',start_at_ms=? WHERE id=?",[$startAt,$id]);
  post2($db,$id,$self['pid'],'sys',['kind'=>'game_begin','song_id'=>$room['active_song_id'],'round_id'=>$room['round_id'],'start_at_ms'=>$startAt,'server_time_ms'=>$now]);
  $db->exec('COMMIT');out2(['ok'=>true,'start_at_ms'=>$startAt,'server_time_ms'=>$now]);
 }

 elseif($action==='room2_ready'){
  // 本地歌曲加载完成 → 准备；房间选角再次按 OK＝取消认领，客户端传 ready=0 撤销准备
  // ★22:35 全员OK后进入 countdown/playing → 锁住，禁止撤ready/换人（倒计时期间不能反悔）
  if(in_array($room['status'],['countdown','playing','settling','completed'],true))fail2('已锁定，不能换人','LOCKED',409);
  $want=(int)($input['ready']??1); $want=($want===0?0:1);
  $coach=(int)($input['coach']??-1); if($coach<0)$coach=-1;
 q2($db,'UPDATE r2_members SET ready=?,coach=? WHERE room_id=? AND pid=?',[$want,$coach,$id,$self['pid']]);
  post2($db,$id,$self['pid'],'sys',['kind'=>($want?'member_ready':'member_unready'),'pid'=>$self['pid'],'ready'=>$want,'coach'=>$coach]);
  // ★23:00 服务端权威开跳：全员 ready（active成员>=1且全 ready）且 status=selecting → 自动 begin，
  //   不再依赖房主客户端本地缓存 checkRoomAllReady（缓存滞后/漏刷新会导致"全OK不开跳"）。
  $beginBroadcast=false;
  if($want===1 && $room['status']==='selecting'){
   $tally=one2($db,"SELECT COUNT(*) n,COALESCE(SUM(ready),0) r FROM r2_members WHERE room_id=? AND state='active'",[$id]);
   if((int)$tally['n']>=1 && (int)$tally['r']===(int)$tally['n']){
    $startAt=ms2()+(int)cfg2($db,'room2_countdown_ms','5000');
    q2($db,"UPDATE r2_rooms SET status='countdown',start_at_ms=? WHERE id=?",[$startAt,$id]);
    post2($db,$id,$self['pid'],'sys',['kind'=>'game_begin','song_id'=>$room['active_song_id'],'round_id'=>$room['round_id'],'start_at_ms'=>$startAt,'server_time_ms'=>ms2()]);
    $beginBroadcast=true;
   }
  }
  $db->exec('COMMIT');out2(['ok'=>true,'ready'=>$want,'begin'=>$beginBroadcast]);
 }

 elseif($action==='room2_score'){
  // 1 秒 1 次上报：分数/连击/判定计数/心率——只上行结果，服务器原样广播给同房其他端
  $score=max(0,(int)($input['score']??0));
  // ★2026-12-12 23:38：房间对局漏跳扣分(E=扣5分)，分数本就会下降。去掉旧的"不能低于已上报分"校验，
  //   允许分数升降；否则扣分上报被409拒绝并在TV端弹出"分数不能低于已上报分数"提示(record 第10次)。
  q2($db,'UPDATE r2_members SET score=? WHERE room_id=? AND pid=?',[$score,$id,$self['pid']]);
  if($room['status']==='countdown'&&$now>=(int)$room['start_at_ms']){
   q2($db,"UPDATE r2_rooms SET status='playing' WHERE id=?",[$id]);
  }
  $data=$input['data']??[];if(!is_array($data))$data=[];
  $data['score']=$score;
  post2($db,$id,$self['pid'],'score',$data);
  $db->exec('COMMIT');out2(['ok'=>true]);
 }

 elseif($action==='room2_finish'){
  // 曲终上报最终分 + 排名（房主已定稿的结算页数据）。断线玩家不得分不参与排名。
  $score=max(0,(int)($input['score']??0));
  $grade=txt2($input['grade']??'',2,true);
  $offline=!empty($input['offline']);
  if($offline){ // 断线玩家：已得分作废、不参与排名
   q2($db,"UPDATE r2_members SET score=0,state='left' WHERE room_id=? AND pid=?",[$id,$self['pid']]);
  }else{
   q2($db,'UPDATE r2_members SET score=?,grade=? WHERE room_id=? AND pid=?',[$score,$grade,$id,$self['pid']]);
   q2($db,'INSERT OR REPLACE INTO r2_result(room_id,round_id,pid,score,grade,finished_ms) VALUES(?,?,?,?,?,?)',[$id,$room['round_id'],$self['pid'],$score,$grade,$now]);
  }
  // ★00:21 房间持续多局：房主曲终后把 status 从 playing 收回 settling（在选歌白名单内）。
  //  旧版 finish 不改 status → 房间永远卡在 playing → 房主再次选歌 409 INVALID_STATE→"选歌失败：操作失败"。
  //  仅房主非 offline 时收回；用 status='playing' 条件避免误改正在开下一局的房间。
  if(!$offline && (int)$self['is_host']===1){
   q2($db,"UPDATE r2_rooms SET status='settling' WHERE id=? AND status='playing'",[$id]);
  }
  post2($db,$id,$self['pid'],'sys',['kind'=>'member_finished','pid'=>$self['pid'],'offline'=>$offline]);
  $db->exec('COMMIT');out2(['ok'=>true]);
 }

 elseif($action==='room2_result'){
  // ★2026-12-12 23:42：结算排名以「当前 active 成员」为主表——每个参与玩家都显示(含0分)；
  //   分数优先取本轮已上报的最终分(r2_result)，还没上报 finish 的用其实时分(r2_members.score)，
  //   没上报就是0分也照显。断线(left)成员才排除。修「房主结算看不到其他玩家分数/0分不显示」(第10次)。
  $round=(string)($input['round_id']??$room['round_id']??'');
  $rows=q2($db,"SELECT m.pid, COALESCE(x.score,m.score) score, COALESCE(x.grade,m.grade) grade, m.nickname,m.region,m.is_host, COALESCE(x.finished_ms,0) finished_ms FROM r2_members m LEFT JOIN r2_result x ON x.room_id=m.room_id AND x.pid=m.pid AND x.round_id=? WHERE m.room_id=? AND m.state='active' ORDER BY score DESC,finished_ms",[$round,$id])->fetchAll(PDO::FETCH_ASSOC);
  $out=[];$prev=null;$rank=0;
  foreach($rows as $i=>$r){
   if($prev===null||(int)$r['score']!==$prev)$rank=$i+1;
   $prev=(int)$r['score'];
   $r['score']=(int)$r['score'];$r['is_host']=(bool)$r['is_host'];$r['rank']=$rank;
   $out[]=$r;
  }
  $db->exec('COMMIT');out2(['round_id'=>$round,'results'=>$out]);
 }

 elseif($action==='room2_leave'){
  if($self['is_host']||activeCount2($db,$id)<=1){
   q2($db,"UPDATE r2_rooms SET status='dissolved',dissolved_ms=? WHERE id=?",[$now,$id]);
   q2($db,"UPDATE r2_members SET state='left' WHERE room_id=?",[$id]);
   post2($db,$id,$self['pid'],'sys',['kind'=>'room_dissolved']);
   $db->exec('COMMIT');out2(['ok'=>true,'dissolved'=>true]);
  }
  q2($db,"UPDATE r2_members SET state='left' WHERE room_id=? AND pid=?",[$id,$self['pid']]);
  post2($db,$id,$self['pid'],'sys',['kind'=>'member_left','pid'=>$self['pid']]);
  $db->exec('COMMIT');out2(['ok'=>true,'dissolved'=>false]);
 }

 elseif($action==='room2_msgs'){
  $since=(int)($_GET['since']??0);
  $limit=max(1,min(500,(int)($_GET['limit']??200)));
  $rows=q2($db,'SELECT seq,from_pid,type,payload,created_ms FROM r2_msg WHERE room_id=? AND seq>? ORDER BY seq LIMIT ?',[$id,$since,$limit])->fetchAll(PDO::FETCH_ASSOC);
  foreach($rows as &$r){$r['seq']=(int)$r['seq'];$r['created_ms']=(int)$r['created_ms'];$r['data']=json_decode($r['payload'],true);unset($r['payload']);}
  $maxSeq=(int)one2($db,'SELECT COALESCE(MAX(seq),0) n FROM r2_msg WHERE room_id=?',[$id])['n'];
  $db->exec('COMMIT');out2(['msgs'=>$rows,'max_seq'=>$maxSeq,'server_time_ms'=>$now]);
 }

 elseif($action==='room2_msg'){
  // 通用小数据中继：聊天 / 打洞信令 / 分数 / 拍号 / 对时请求
  $type=txt2($input['type']??'',16);
  if(!in_array($type,['chat','signal','score','beat','sync','cancel_sel'],true))fail2('消息类型无效','BAD_TYPE'); // ★22:25 加 cancel_sel
  $payload=$input['data']??null;
  if(!is_array($payload))fail2('消息内容无效');
  // 仅做大小限制，不解析语义；★歌曲文件绝不通过此接口
  $seq=post2($db,$id,$self['pid'],$type,$payload);
  $db->exec('COMMIT');out2(['ok'=>true,'seq'=>$seq]);
 }

 else{fail2('接口不存在','NOT_FOUND',404);}

}catch(Room2Error $e){
 if(isset($db)){try{$db->exec('ROLLBACK');}catch(Exception $ignored){}}
 out2(['error'=>$e->getMessage(),'code'=>$e->roomCode],$e->status);
}catch(Throwable $e){
 if(isset($db)){try{$db->exec('ROLLBACK');}catch(Exception $ignored){}}
 out2(['error'=>'服务器错误','code'=>'INTERNAL','detail'=>$e->getMessage()],500);
}
