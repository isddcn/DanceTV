<?php
declare(strict_types=1);
/* Automatically count successful authenticated requests from existing game clients. */
if (!defined('JDTV_API_ENTRY')) return;
$activityAction=(string)($_GET['action']??'');
$activityAllowed=in_array($activityAction,['versions','version_image','version_unknown_image','version_report','song_report','submit','pk_list','pk_create','pk_join','pk_start','pk_state','pk_ready','pk_score','pk_finish','room_create','room_join','room_start','room_state','room_score','room_finish'],true);
if ($activityAllowed) register_shutdown_function(static function (): void {
 try {
  $status=http_response_code();if($status!==false&&($status<200||$status>=300))return;
  $key=(string)($_SERVER['HTTP_X_API_KEY']??'');$ip=(string)($_SERVER['REMOTE_ADDR']??'');
  if($key===''||strlen($key)>256||!filter_var($ip,FILTER_VALIDATE_IP))return;
  $packed=inet_pton($ip);if($packed===false)return;$ip=inet_ntop($packed);
  $db=$GLOBALS['db']??null;if(!$db instanceof PDO)return;
  $q=$db->prepare('SELECT 1 FROM api_keys WHERE key_hash=?');$q->execute([hash('sha256',$key)]);if(!$q->fetchColumn())return;
  $now=time();$day=(new DateTimeImmutable('@'.$now))->setTimezone(new DateTimeZone('Asia/Shanghai'))->format('Y-m-d');
  $version=$_SERVER['HTTP_X_APP_VERSION']??($_POST['app_version']??($GLOBALS['input']['app_version']??($GLOBALS['v']['app_version']??null))); 
  if(!is_string($version)||($version=trim($version))===''||strlen($version)>100||!preg_match('//u',$version)||preg_match('/[\x00-\x1f\x7f]/',$version))$version='';
  $q=$db->prepare('SELECT last_seen,app_version FROM app_activity WHERE day=? AND ip=?');$q->execute([$day,$ip]);$existing=$q->fetch(PDO::FETCH_ASSOC);
  if($existing&&(int)$existing['last_seen']>$now-60&&($version===''||$version===(string)$existing['app_version']))return;
  // ★空版本请求不覆盖已上报的真实版本：启动 app_activity / 带版本头的请求写入过版本后，
  //  后续 versions/cover/pk/room 等未带版本字段的自动记录不得把它冲成“未上报”。
  if($version===''&&$existing){$oldVer=(string)($existing['app_version']??'');if($oldVer!==''&&$oldVer!=='未上报')$version=$oldVer;}
  if(function_exists('region_for_ip'))$region=region_for_ip($ip);
  elseif(function_exists('pk_region'))$region=pk_region($db,$ip);
  elseif(function_exists('roomregion'))$region=roomregion($db,$ip);
  else $region='未知地区';
  $q=$db->prepare("INSERT INTO app_activity(day,ip,region,app_version,last_seen) VALUES(?,?,?,?,?) ON CONFLICT(day,ip) DO UPDATE SET region=excluded.region,app_version=excluded.app_version,last_seen=excluded.last_seen WHERE excluded.last_seen>=app_activity.last_seen");
  $q->execute([$day,$ip,$region,$version===''?'未上报':$version,$now]);
 } catch(Throwable $e) {error_log('Automatic activity: '.$e->getMessage());}
});
