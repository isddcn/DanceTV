<?php
declare(strict_types=1);
if(!isset($db)||!function_exists('admin')||!admin()){http_response_code(403);exit;}
header('Cache-Control: no-store');
if($_SERVER['REQUEST_METHOD']==='POST'){
 csrf();$kind=(string)($_POST['kind']??'');$id=(string)($_POST['id']??'');
 try{
  if($kind==='score'){
   if(!preg_match('/^[1-9][0-9]{0,18}$/D',$id))jsonout(['error'=>'成绩编号无效'],400);
   $db->exec('BEGIN IMMEDIATE');$q=$db->prepare('DELETE FROM scores WHERE id=?');$q->execute([$id]);if($q->rowCount()!==1){$db->exec('ROLLBACK');jsonout(['error'=>'成绩不存在或已删除'],404);}$db->exec('COMMIT');
   jsonout(['ok'=>true,'message'=>'成绩已删除，歌曲榜及玩家榜将重新计算']);
  }
  if($kind==='pk'){
   if(!preg_match('/^[a-f0-9]{32}$/D',$id))jsonout(['error'=>'对局编号无效'],400);
   $db->exec('BEGIN IMMEDIATE');$q=$db->prepare("SELECT id FROM pk_matches WHERE id=? AND status='completed'");$q->execute([$id]);if(!$q->fetchColumn()){$db->exec('ROLLBACK');jsonout(['error'=>'对局不存在或尚未结束'],404);}
   $q=$db->prepare('DELETE FROM pk_results WHERE match_id=?');$q->execute([$id]);$q=$db->prepare('DELETE FROM pk_members WHERE match_id=?');$q->execute([$id]);$q=$db->prepare("DELETE FROM pk_matches WHERE id=? AND status='completed'");$q->execute([$id]);if($q->rowCount()!==1)throw new RuntimeException('对局状态已改变');$db->exec('COMMIT');
   jsonout(['ok'=>true,'message'=>'PK 对局和战绩已删除，玩家歌曲成绩保留']);
  }
  jsonout(['error'=>'无效操作'],400);
 }catch(Throwable $e){try{$db->exec('ROLLBACK');}catch(Throwable $ignored){}error_log('ranking management: '.$e->getMessage());jsonout(['error'=>'删除失败，请稍后重试'],500);}
}
if($_SERVER['REQUEST_METHOD']!=='GET')jsonout(['error'=>'请求方式无效'],405);
$kind=(string)($_GET['kind']??'score');$query=trim((string)($_GET['q']??''));$page=max(1,min(100000,(int)($_GET['page']??1)));$size=20;$offset=($page-1)*$size;
if(strlen($query)>128||!preg_match('//u',$query)||preg_match('/[\x00-\x1f\x7f]/',$query))jsonout(['error'=>'搜索内容无效'],400);
if(!in_array($kind,['score','pk'],true))jsonout(['error'=>'类型无效'],400);
try{
 $bySong=[];$matching=[];foreach(songs() as $song){$id=(string)$song['id'];$bySong[$id]=$song;if($query!==''&&(stripos((string)($song['title']??''),$query)!==false||stripos((string)($song['artist']??''),$query)!==false))$matching[]=$id;}
 // Keep the query below the minimum SQLite parameter limit.
 $matching=array_slice($matching,0,500);$where='';$args=[];
 if($kind==='score'){
  if($query!==''){$like='%'.$query.'%';$where=' WHERE (s.player LIKE ? OR p.nickname LIKE ? OR s.ip LIKE ? OR s.song LIKE ?';$args=[$like,$like,$like,$like];if($matching){$where.=' OR s.song IN ('.implode(',',array_fill(0,count($matching),'?')).')';$args=array_merge($args,$matching);}$where.=')';}
  $base=' FROM scores s LEFT JOIN players p ON p.id=s.player'.$where;
  $q=$db->prepare('SELECT COUNT(*)'.$base);$q->execute($args);$total=(int)$q->fetchColumn();
  $q=$db->prepare('SELECT s.id,s.song,s.player,s.score,s.ip,s.region,s.created,p.nickname'.$base.' ORDER BY s.created DESC,s.id DESC LIMIT '.$size.' OFFSET '.$offset);$q->execute($args);$items=[];
  foreach($q as $r){$song=$bySong[$r['song']]??[];$items[]=['id'=>(int)$r['id'],'song_id'=>(string)$r['song'],'title'=>(string)($song['title']??$r['song']),'artist'=>(string)($song['artist']??''),'player'=>(string)$r['player'],'nickname'=>(string)($r['nickname']?:$r['player']),'score'=>(int)$r['score'],'ip'=>(string)$r['ip'],'region'=>clean_region((string)$r['region']),'time'=>date('Y-m-d H:i:s',(int)$r['created'])];}
 }else{
  $where=" WHERE m.status='completed'";
  if($query!==''){$like='%'.$query.'%';$where.=' AND (m.id LIKE ? OR m.song_id LIKE ? OR EXISTS(SELECT 1 FROM pk_members pm LEFT JOIN players p ON p.id=pm.player_id WHERE pm.match_id=m.id AND (pm.player_id LIKE ? OR p.nickname LIKE ? OR pm.ip LIKE ?))';$args=[$like,$like,$like,$like,$like];if($matching){$where.=' OR m.song_id IN ('.implode(',',array_fill(0,count($matching),'?')).')';$args=array_merge($args,$matching);}$where.=')';}
  $base=' FROM pk_matches m'.$where.' AND EXISTS(SELECT 1 FROM pk_results r WHERE r.match_id=m.id)';
  $q=$db->prepare('SELECT COUNT(*)'.$base);$q->execute($args);$total=(int)$q->fetchColumn();
  $q=$db->prepare('SELECT m.id,m.song_id,m.ended_at'.$base.' ORDER BY m.ended_at DESC,m.id DESC LIMIT '.$size.' OFFSET '.$offset);$q->execute($args);$matches=$q->fetchAll(PDO::FETCH_ASSOC);$items=[];
  $p=$db->prepare('SELECT r.player_id,r.score,r.rank,pm.ip,p.nickname FROM pk_results r LEFT JOIN pk_members pm ON pm.match_id=r.match_id AND pm.player_id=r.player_id LEFT JOIN players p ON p.id=r.player_id WHERE r.match_id=? ORDER BY r.rank,r.player_id');
  foreach($matches as $m){$song=$bySong[$m['song_id']]??[];$p->execute([$m['id']]);$players=[];foreach($p as $r)$players[]=['player'=>(string)$r['player_id'],'nickname'=>(string)($r['nickname']?:$r['player_id']),'ip'=>(string)($r['ip']??''),'score'=>(int)$r['score'],'rank'=>(int)$r['rank']];$items[]=['id'=>(string)$m['id'],'song_id'=>(string)$m['song_id'],'title'=>(string)($song['title']??$m['song_id']),'time'=>date('Y-m-d H:i:s',(int)$m['ended_at']),'players'=>$players];}
 }
 jsonout(['kind'=>$kind,'page'=>$page,'page_size'=>$size,'total'=>$total,'entries'=>$items]);
}catch(Throwable $e){error_log('ranking list: '.$e->getMessage());jsonout(['error'=>'记录加载失败，请稍后重试'],500);}
