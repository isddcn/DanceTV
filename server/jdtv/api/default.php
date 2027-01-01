<?php
define('JDTV_API_ENTRY',true);
require_once dirname(__DIR__).'/activity-auto.php';
$action=(string)($_GET['action']??'');
if(str_starts_with($action,'room2_')) require dirname(__DIR__).'/room2.php';
elseif(str_starts_with($action,'room_')) require dirname(__DIR__).'/room.php';
elseif($action==='password_mode' || str_starts_with($action,'pk_')) require dirname(__DIR__).'/pk.php';
else require dirname(__DIR__).'/app.php';
