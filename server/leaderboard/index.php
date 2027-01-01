<?php
declare(strict_types=1);
/* Private state uses guarded PHP files so this installation can run in a single web directory. */
header('X-Content-Type-Options: nosniff'); header('Referrer-Policy: no-referrer');
header("Content-Security-Policy: default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
$datadir=getenv('JDTV_BOARD_DATA') ?: dirname(__DIR__,2).'/board-data';
if (!is_dir($datadir) && !@mkdir($datadir,0700,true)) { http_response_code(500);exit('无法创建数据目录，请设置 JDTV_BOARD_DATA 并给予 PHP 用户写入权限。'); }
foreach (['cache','covers','avatars','auto-covers','auto-avatars','avatar-map'] as $sub) if (!is_dir($datadir.'/'.$sub) && !@mkdir($datadir.'/'.$sub,0700,true)) {http_response_code(500);exit('无法创建数据子目录，请检查 private 文件夹的写入权限。');}
$configPath=$datadir.'/settings.php';
const STATE_GUARD="<?php http_response_code(404); exit; ?>\n";
function read_state(string $path):mixed {$body=@file_get_contents($path);if(!is_string($body)||!str_starts_with($body,STATE_GUARD))return null;return json_decode(substr($body,strlen(STATE_GUARD)),true);}
function write_state(string $path,mixed $value):void {$body=STATE_GUARD.json_encode($value,JSON_UNESCAPED_UNICODE|JSON_UNESCAPED_SLASHES|JSON_INVALID_UTF8_SUBSTITUTE);$temp=dirname($path).'/.state-'.bin2hex(random_bytes(16)).'.php';$f=@fopen($temp,'xb');if(!$f)throw new RuntimeException('无法保存数据，请检查目录权限');@chmod($temp,0600);$ok=fwrite($f,$body)===strlen($body);fclose($f);if(!$ok||!rename($temp,$path)){@unlink($temp);throw new RuntimeException('无法更新数据，请检查目录权限');}}

function settings(): array {global $configPath;$v=read_state($configPath);return is_array($v)?$v:[];}
function save_settings(array $v):void {global $configPath;write_state($configPath,$v);}
function h($s):string{return htmlspecialchars((string)$s,ENT_QUOTES|ENT_SUBSTITUTE,'UTF-8');}
function respond(array $v,int $status=200):never {http_response_code($status);header('Content-Type: application/json; charset=utf-8');header('Cache-Control: no-store');echo json_encode($v,JSON_UNESCAPED_UNICODE|JSON_INVALID_UTF8_SUBSTITUTE);exit;}
function source(array $cfg,string $action,array $params=[],bool $force=false):array {
 global $datadir;
 $url=$cfg['api_url']??'';if(!$url)throw new RuntimeException('请先在后台配置接口地址');
 $query=['action'=>$action]+$params;$cache=$datadir.'/cache/'.hash('sha256',$url.'|'.($cfg['api_key']??'').'|'.http_build_query($query)).'.php';
 $ttl=max(15,min(3600,(int)($cfg['cache_seconds']??60)));$old=read_state($cache);
 if(!$force&&is_array($old)&&filemtime($cache)>=time()-$ttl)return $old;
 if(!function_exists('curl_init'))throw new RuntimeException('PHP 缺少 cURL 扩展');
 $ch=curl_init($url.(str_contains($url,'?')?'&':'?').http_build_query($query));
 $headers=['Accept: application/json'];if(($cfg['api_key']??'')!=='')$headers[]='X-API-Key: '.$cfg['api_key'];
 curl_setopt_array($ch,[CURLOPT_RETURNTRANSFER=>true,CURLOPT_HTTPHEADER=>$headers,CURLOPT_CONNECTTIMEOUT=>4,CURLOPT_TIMEOUT=>12,CURLOPT_FOLLOWLOCATION=>false,CURLOPT_MAXFILESIZE=>8*1024*1024,CURLOPT_PROTOCOLS=>CURLPROTO_HTTPS|CURLPROTO_HTTP]);
 $body=curl_exec($ch);$code=(int)curl_getinfo($ch,CURLINFO_RESPONSE_CODE);curl_close($ch);
 $data=is_string($body)&&strlen($body)<=8*1024*1024?json_decode($body,true):null;
 if($code!==200||!is_array($data)||isset($data['error'])) {if(!$force&&is_array($old))return $old;throw new RuntimeException('上游接口不可用，请检查地址、密钥和网络');}
 $required=match($action){'songs'=>'songs','home','players','leaderboard','public_pk_board'=>'entries',default=>null};
 if($required!==null&&(!isset($data[$required])||!is_array($data[$required])||!array_is_list($data[$required]))) {if(!$force&&is_array($old))return $old;throw new RuntimeException('上游接口数据格式无效');}
 write_state($cache,$data);return $data;
}
function period_value(string $p):string {return preg_match('/^(week|month|quarter|year|all|event:[0-9]+)$/D',$p)?$p:'month';}
function song_id($s):string {return is_string($s)&&strlen($s)<=128&&!preg_match('/[\x00-\x1f\x7f]/',$s)?$s:'';}
function cleanrow(array $r):array {
 global $datadir,$cfg;
 $player=(string)($r['player']??'');$hash=hash('sha256',$player);$manual=$datadir.'/avatars/'.$hash.'.img';$has=(int)($r['has_avatar']??0)===1;
 if($player!==''&&$has&&($cfg['auto_images']??'1')==='1'){$map=$datadir.'/avatar-map/'.$hash.'.php';if(!is_file($map))write_state($map,['id'=>$player]);}
 $avatar=($player!==''&&(is_file($manual)||($has&&($cfg['auto_images']??'1')==='1')))?'?action=avatar&hash='.$hash.'&v='.rawurlencode((string)($cfg['image_cache_after']??'0')).'-'.(is_file($manual)?filemtime($manual):'auto'):'';
 return ['avatar'=>$avatar,'bilibili_uid'=>(preg_match('/^[1-9][0-9]{0,19}$/D',(string)($r['bilibili_uid']??''))?(string)$r['bilibili_uid']:''),'nickname'=>(string)($r['nickname']??'玩家'),'region'=>(string)($r['region']??''),'score'=>(int)($r['score']??0),'total_score'=>(int)($r['total_score']??0),'song_count'=>(int)($r['song_count']??0),'wins'=>(int)($r['wins']??0),'matches'=>(int)($r['matches']??0),'win_rate'=>(float)($r['win_rate']??0),'created'=>(int)($r['created']??0)];
}
function songs_index(array $cfg):array {$index=[];foreach(source($cfg,'songs')['songs'] as $s)if(is_array($s)&&($id=song_id($s['id']??''))!=='')$index[$id]=['id'=>$id,'title'=>(string)($s['title']??''),'artist'=>(string)($s['artist']??''),'cover'=>(string)($s['cover']??''),'reported'=>!empty($s['cover_url'])];return $index;}
function cover_hash(string $id):string{return hash('sha256',$id);}
function folder_cover(?array $song):?string {if(!$song)return null;$name=(string)($song['cover']??'');if($name===''||$name!==basename(str_replace('\\','/',$name))||!preg_match('/\.(jpe?g|png|webp)$/i',$name))return null;$file=__DIR__.'/covers/'.$name;return is_file($file)?$file:null;}
function localcover(string $id,?array $song=null):string {global $datadir,$cfg;$file=$datadir.'/covers/'.cover_hash($id).'.img';$folder=folder_cover($song);return (is_file($file)||$folder||($cfg['auto_images']??'1')==='1')?'?action=cover&id='.rawurlencode($id).'&v='.rawurlencode((string)($cfg['image_cache_after']??'0')).'-'.(is_file($file)?filemtime($file):($folder?filemtime($folder):'auto')):'placeholder.svg';}
function image_source_url(array $cfg,string $kind,string $id,?array $song=null):string {
 $api=(string)($cfg['api_url']??'');$parts=parse_url($api);if(!$parts||!in_array($parts['scheme']??'',['http','https'],true)||empty($parts['host']))return '';
 if($kind==='avatar'||($song['reported']??false))return $api.(str_contains($api,'?')?'&':'?').http_build_query(['action'=>$kind==='avatar'?'avatar':'song_cover','id'=>$id]);
 $file=(string)($song['cover']??'');if($file===''||$file!==basename(str_replace('\\','/',$file))||!preg_match('/\.(jpe?g|png|webp)$/i',$file))return '';
 $site=rtrim(str_replace('\\','/',dirname(dirname($parts['path']??'/api/default.php'))),'/');if($site==='.')$site='';
 $host=$parts['host'];if(str_contains($host,':')&&!str_starts_with($host,'['))$host='['.$host.']';$origin=$parts['scheme'].'://'.$host.(isset($parts['port'])?':'.$parts['port']:'');return $origin.$site.'/covers/'.rawurlencode($file);
}
function auto_image(array $cfg,string $kind,string $id,?array $song=null):?string {
 global $datadir;
 if(($cfg['auto_images']??'1')!=='1'||!function_exists('curl_init'))return null;
 $dir=$datadir.'/auto-'.($kind==='cover'?'covers':'avatars');$hash=hash('sha256',(string)($cfg['api_url']??'').'|'.$id.'|'.($song['cover']??''));$file=$dir.'/'.$hash.'.img';$miss=$dir.'/'.$hash.'.php';
 $ttl=max(3600,min(604800,(int)($cfg['image_cache_seconds']??86400)));$after=(float)($cfg['image_cache_after']??0);$mtime=is_file($file)?filemtime($file):0;
 if($mtime&&$mtime>=$after&&$mtime>=time()-$ttl)return $file;
 $last=read_state($miss);if(is_array($last)&&($last['time']??0)>time()-300&&($last['time']??0)>=$after)return $mtime?$file:null;
 $url=image_source_url($cfg,$kind,$id,$song);if($url==='')return $mtime?$file:null;
 $bytes='';$max=2*1024*1024;$ch=curl_init($url);$headers=[];if(($cfg['api_key']??'')!=='')$headers[]='X-API-Key: '.$cfg['api_key'];
 curl_setopt_array($ch,[CURLOPT_HTTPHEADER=>$headers,CURLOPT_CONNECTTIMEOUT=>3,CURLOPT_TIMEOUT=>8,CURLOPT_FOLLOWLOCATION=>false,CURLOPT_PROTOCOLS=>CURLPROTO_HTTPS|CURLPROTO_HTTP,CURLOPT_WRITEFUNCTION=>function($ch,$chunk)use(&$bytes,$max){if(strlen($bytes)+strlen($chunk)>$max)return 0;$bytes.=$chunk;return strlen($chunk);}]);
 $ok=curl_exec($ch);$status=(int)curl_getinfo($ch,CURLINFO_RESPONSE_CODE);curl_close($ch);$info=$ok!==false&&$status===200?@getimagesizefromstring($bytes):false;
 if(!$info||!in_array($info['mime'],['image/jpeg','image/png','image/webp'],true)){write_state($miss,['time'=>time()]);return $mtime?$file:null;}
 $temp=$dir.'/.image-'.bin2hex(random_bytes(16));if(file_put_contents($temp,$bytes,LOCK_EX)===false)return $mtime?$file:null;@chmod($temp,0600);if(!rename($temp,$file)){@unlink($temp);return $mtime?$file:null;}@unlink($miss);return $file;
}
function send_image(?string $file):never {if(!$file||!is_file($file)){http_response_code(404);exit;}$info=@getimagesize($file);if(!$info||!in_array($info['mime'],['image/jpeg','image/png','image/webp'],true)){http_response_code(404);exit;}header('Content-Type: '.$info['mime']);header('Cache-Control: public,max-age=300');readfile($file);exit;}
$cfg=settings();$action=(string)($_GET['action']??'');
if($action==='cover'){ $id=song_id($_GET['id']??'');if($id===''){http_response_code(404);exit;}$file=$datadir.'/covers/'.cover_hash($id).'.img';if(is_file($file))send_image($file);try{$songs=songs_index($cfg);$song=$songs[$id]??null;$folder=folder_cover($song);if($folder)send_image($folder);send_image($song?auto_image($cfg,'cover',$id,$song):null);}catch(Throwable $e){http_response_code(404);exit;} }
if($action==='avatar'){ $hash=(string)($_GET['hash']??'');if(!preg_match('/^[a-f0-9]{64}$/D',$hash)){http_response_code(404);exit;}$file=$datadir.'/avatars/'.$hash.'.img';if(is_file($file))send_image($file);try{$map=read_state($datadir.'/avatar-map/'.$hash.'.php');$id=is_array($map)?(string)($map['id']??''):'';if($id===''||!hash_equals($hash,hash('sha256',$id))){http_response_code(404);exit;}send_image(auto_image($cfg,'avatar',$id));}catch(Throwable $e){http_response_code(404);exit;} }
if($action==='data') {try {
 $kind=(string)($_GET['kind']??'options');
 if($kind==='options'){$o=source($cfg,'options');$events=[];foreach(($o['events']??[]) as $e)if(is_array($e)&&isset($e['id'],$e['name']))$events[]=['id'=>(int)$e['id'],'name'=>(string)$e['name']];respond(['title'=>(string)($o['home_title']??'排行榜'),'period'=>period_value((string)($o['home_period']??'month')),'events'=>$events]);}
 $p=period_value((string)($_GET['period']??'month'));
 if($kind==='songs'){$songs=songs_index($cfg);$entries=source($cfg,'home',['period'=>$p])['entries'];$out=[];foreach($entries as $r){$id=song_id($r['song']??'');if($id===''||!isset($songs[$id])||(int)($r['score']??0)<=0)continue;$song=$songs[$id];$out[]=['id'=>$id,'title'=>$song['title'],'artist'=>$song['artist'],'cover'=>localcover($id,$song),'player'=>cleanrow($r)];}respond(['entries'=>$out]);}
 if($kind==='song'){$id=song_id($_GET['id']??'');if($id==='')respond(['error'=>'无效歌曲'],400);$out=[];foreach(source($cfg,'leaderboard',['song'=>$id,'period'=>$p])['entries'] as $r)if((int)($r['score']??0)>0)$out[]=cleanrow($r);respond(['entries'=>$out]);}
 if(in_array($kind,['players','pk'],true)){$rows=source($cfg,$kind==='pk'?'public_pk_board':'players',['period'=>$p])['entries'];respond(['entries'=>array_map('cleanrow',array_filter($rows,'is_array'))]);}respond(['error'=>'无效请求'],400);
 }catch(Throwable $e){respond(['error'=>'排行榜暂时不可用，请稍后重试'],503);} }
if($action==='admin'){
 session_set_cookie_params(['httponly'=>true,'secure'=>!empty($_SERVER['HTTPS'])&&$_SERVER['HTTPS']!=='off','samesite'=>'Strict']);session_start();
 if(empty($_SESSION['csrf']))$_SESSION['csrf']=bin2hex(random_bytes(32));$msg='';$err='';
 if($_SERVER['REQUEST_METHOD']==='POST'){
  try {if(!hash_equals($_SESSION['csrf'],(string)($_POST['csrf']??'')))throw new RuntimeException('页面已过期，请刷新后重试');$op=(string)($_POST['op']??'');
   if($op==='setup'&&empty($cfg['password_hash'])){$u=trim((string)($_POST['username']??''));$pw=(string)($_POST['password']??'');if(strlen($u)<3||strlen($u)>80||strlen($pw)<10)throw new RuntimeException('用户名至少 3 个字符，密码至少 10 个字符');$cfg['username']=$u;$cfg['password_hash']=password_hash($pw,PASSWORD_DEFAULT);save_settings($cfg);session_regenerate_id(true);$_SESSION['admin']=true;$msg='管理员已创建，请配置国内接口';}
   elseif($op==='login'&&!empty($cfg['password_hash'])){ $lock=$datadir.'/login-attempts.php';$t=read_state($lock)?:[];$t=array_values(array_filter($t,fn($x)=>$x>time()-900));if(count($t)>=10)throw new RuntimeException('登录尝试过多，请 15 分钟后重试');if(!hash_equals((string)$cfg['username'],(string)($_POST['username']??''))||!password_verify((string)($_POST['password']??''),$cfg['password_hash'])){$t[]=time();write_state($lock,$t);throw new RuntimeException('用户名或密码错误');}@unlink($lock);session_regenerate_id(true);$_SESSION['admin']=true;$msg='登录成功';}
   elseif(empty($_SESSION['admin']))throw new RuntimeException('请先登录');
   elseif($op==='logout'){$_SESSION=[];session_destroy();header('Location: ?action=admin');exit;}
   elseif($op==='settings'){ $url=trim((string)($_POST['api_url']??''));$parts=parse_url($url);if(!$parts||!in_array($parts['scheme']??'',['https','http'],true)||empty($parts['host'])||isset($parts['user'])||isset($parts['pass'])||isset($parts['query'])||isset($parts['fragment']))throw new RuntimeException('接口地址应为完整 http(s) 地址，不能包含参数或账号密码');$key=trim((string)($_POST['api_key']??''));if(preg_match('/[\r\n]/',$key)||strlen($key)>256)throw new RuntimeException('密钥格式无效');$cfg['api_url']=$url;if($key!=='')$cfg['api_key']=$key;if(isset($_POST['clear_key']))$cfg['api_key']='';$cfg['cache_seconds']=max(15,min(3600,(int)($_POST['cache_seconds']??60)));save_settings($cfg);$msg='设置已保存';}
   elseif($op==='image_settings'){$cfg['auto_images']=isset($_POST['auto_images'])?'1':'0';$hours=max(1,min(168,(int)($_POST['image_cache_hours']??24)));$cfg['image_cache_seconds']=$hours*3600;save_settings($cfg);$msg='图片自动拉取设置已保存';}
   elseif($op==='refresh_images'){$cfg['image_cache_after']=microtime(true);save_settings($cfg);$msg='已标记自动图片缓存，下次访问时重新拉取；手动上传的图片保持不变';}
   elseif($op==='test'){source($cfg,'options',[],true);source($cfg,'songs',[],true);$msg='连接成功，已读取榜单设置和歌曲资料';}
   elseif($op==='password'){if(!password_verify((string)($_POST['old_password']??''),$cfg['password_hash']))throw new RuntimeException('原密码错误');$pw=(string)($_POST['new_password']??'');if(strlen($pw)<10)throw new RuntimeException('新密码至少 10 个字符');$cfg['password_hash']=password_hash($pw,PASSWORD_DEFAULT);save_settings($cfg);session_regenerate_id(true);$msg='密码已修改';}
   elseif($op==='covers'){$list=songs_index($cfg);$byName=[];foreach($list as $s){$id=$s['id'];$byName[mb_strtolower($id,'UTF-8')][]=$id;$stem=pathinfo(basename($s['cover']),PATHINFO_FILENAME);if($stem!==''&&mb_strtolower($stem,'UTF-8')!==mb_strtolower($id,'UTF-8'))$byName[mb_strtolower($stem,'UTF-8')][]=$id;}$n=0;$skipped=0;$files=$_FILES['covers']??[];foreach(($files['name']??[]) as $i=>$filename){$stem=mb_strtolower(pathinfo(basename($filename),PATHINFO_FILENAME),'UTF-8');$matches=array_values(array_unique($byName[$stem]??[]));$tmp=$files['tmp_name'][$i]??'';$info=@getimagesize($tmp);if(count($matches)!==1||($files['error'][$i]??1)!==UPLOAD_ERR_OK||($files['size'][$i]??0)>2*1024*1024||!$info||!in_array($info['mime'],['image/jpeg','image/png','image/webp'],true)){$skipped++;continue;}if(move_uploaded_file($tmp,$datadir.'/covers/'.cover_hash($matches[0]).'.img'))$n++;else $skipped++;}$msg='已导入 '.$n.' 张，跳过 '.$skipped.' 张（无匹配、重名或格式不符）';}
   elseif($op==='avatars'){$n=0;$skipped=0;$files=$_FILES['avatars']??[];foreach(($files['name']??[]) as $i=>$filename){$id=pathinfo(basename($filename),PATHINFO_FILENAME);$tmp=$files['tmp_name'][$i]??'';$info=@getimagesize($tmp);if($id===''||strlen($id)>128||($files['error'][$i]??1)!==UPLOAD_ERR_OK||($files['size'][$i]??0)>2*1024*1024||!$info||!in_array($info['mime'],['image/jpeg','image/png','image/webp'],true)){$skipped++;continue;}if(move_uploaded_file($tmp,$datadir.'/avatars/'.hash('sha256',$id).'.img'))$n++;else $skipped++;}$msg='已导入 '.$n.' 张头像，跳过 '.$skipped.' 张';}
   else throw new RuntimeException('无效操作');
  }catch(Throwable $e){$err=$e->getMessage();}
 }
 $csrf=h($_SESSION['csrf']??'');$logged=!empty($_SESSION['admin']);
 echo '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>海外榜单管理</title><link rel="stylesheet" href="style.css"><body><main class="admin"><a href="./">← 返回榜单</a><h1>海外榜单管理</h1>';
 if($msg)echo '<p class="notice">'.h($msg).'</p>';if($err)echo '<p class="error">'.h($err).'</p>';
 $form=fn($op)=>'<form method="post" enctype="multipart/form-data"><input type="hidden" name="csrf" value="'.$csrf.'"><input type="hidden" name="op" value="'.h($op).'">';
 if(!$logged){$setup=empty($cfg['password_hash']);echo '<section><h2>'.($setup?'首次创建管理员':'管理员登录').'</h2>'.$form($setup?'setup':'login').'<label>用户名<input name="username" required autocomplete="username"></label><label>密码<input name="password" type="password" required autocomplete="'.($setup?'new-password':'current-password').'"></label>'.($setup?'<p>密码至少 10 个字符。请通过 HTTPS 访问后台。</p>':'').'<button>继续</button></form></section>';}
 else {echo '<section><h2>国内数据源</h2>'.$form('settings').'<label>API 地址<input name="api_url" value="'.h($cfg['api_url']??'').'" placeholder="https://example.com/jdtv/api/default.php" required></label><label>API 密钥<input name="api_key" type="password" autocomplete="new-password" placeholder="'.(!empty($cfg['api_key'])?'已设置，留空保留':'可选，部分接口需要').' "></label><label class="check"><input type="checkbox" name="clear_key"> 清除已保存密钥</label><label>缓存时间（秒）<input type="number" name="cache_seconds" min="15" max="3600" value="'.h($cfg['cache_seconds']??60).'"></label><button>保存配置</button></form>'.$form('test').'<button class="secondary">测试连接</button></form></section>';
 echo '<section><h2>图片自动拉取</h2><p>榜单用到的歌曲封面和玩家头像由海外服务器从国内获取并缓存，浏览器不会直接请求国内地址。手动上传的图片优先，index/covers 文件夹中的原封面也会自动识别。</p>'.$form('image_settings').'<label class="check"><input type="checkbox" name="auto_images"'.(($cfg['auto_images']??'1')==='1'?' checked':'').'> 开启自动拉取</label><label>图片缓存时间（小时）<input type="number" name="image_cache_hours" min="1" max="168" value="'.h((int)(($cfg['image_cache_seconds']??86400)/3600)).'"></label><button>保存图片设置</button></form>'.$form('refresh_images').'<button class="secondary">刷新自动图片缓存</button></form><p>刷新后在图片下次显示时重新获取，不影响手动上传的图片。</p></section>';
 echo '<section><h2>上传歌曲封面</h2><p>图片文件名使用歌曲 ID 或国内封面文件名，支持批量选择 JPG、PNG、WebP，每张不超过 2 MB。重名或无法匹配的文件会跳过。上传前请先测试数据源连接。</p>'.$form('covers').'<label>选择图片<input type="file" name="covers[]" multiple accept="image/jpeg,image/png,image/webp" required></label><button>导入封面</button></form></section>';
 echo '<section><h2>上传玩家头像</h2><p>图片文件名使用玩家 ID，支持批量选择 JPG、PNG、WebP，每张不超过 2 MB。未上传时显示默认头像。</p>'.$form('avatars').'<label>选择头像<input type="file" name="avatars[]" multiple accept="image/jpeg,image/png,image/webp" required></label><button>导入头像</button></form></section>';
 echo '<section><h2>修改管理员密码</h2>'.$form('password').'<label>原密码<input type="password" name="old_password" required></label><label>新密码<input type="password" name="new_password" required minlength="10"></label><button>修改密码</button></form></section>'.$form('logout').'<button class="secondary">退出登录</button></form>';}
 echo '</main></body></html>';exit;
}
?>
<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>舞动榜单</title><link rel="stylesheet" href="style.css"></head><body><div class="shell"><header><a class="brand" href="./"><span>✦</span> 舞动榜单</a><nav><button class="tab active" data-kind="songs">歌曲榜</button><button class="tab" data-kind="players">玩家榜</button><button class="tab" data-kind="pk">PK 榜</button></nav></header><main><div class="intro"><p class="eyebrow">DANCE · LEADERBOARD</p><h1 id="title">每一次起舞<br><em>都值得闪耀。</em></h1><p>每一份热爱，都有属于自己的舞台。</p></div><div class="toolbar"><div><p class="eyebrow">THE LEADERBOARD</p><h2 id="board-title">歌曲榜</h2></div><div class="controls"><select id="period" aria-label="榜单周期"></select></div></div><p id="message" class="hint" aria-live="polite"></p><div id="results" class="song-grid"></div></main><footer>KEEP ON DANCING ✦</footer></div><dialog id="song-dialog"><div class="dialog-head"><h2 id="song-title"></h2><button id="close-dialog" aria-label="关闭">×</button></div><p class="hint">单曲排行榜 · 每位玩家取该周期内最高分</p><div id="song-entries"></div></dialog><dialog id="bili-dialog" class="bili-dialog" aria-labelledby="bili-title" aria-describedby="bili-message"><div class="bili-icon">B</div><h2 id="bili-title">即将前往 B 站</h2><p id="bili-message"></p><div class="bili-actions"><button type="button" id="bili-cancel">取消</button><a id="bili-open" target="_blank" rel="noopener noreferrer">继续前往 ↗</a></div></dialog><script src="app.js?v=score-date" defer></script></body></html>
