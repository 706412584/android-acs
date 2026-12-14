<?php
$osName = 'Unknown';
$osRelease = @file_get_contents('/etc/os-release');
if (is_string($osRelease) && preg_match('/^PRETTY_NAME="?([^"\r\n]*)"?$/m', $osRelease, $matches)) {
    $osName = $matches[1];
}
$escapedOsName = htmlspecialchars($osName, ENT_QUOTES, 'UTF-8');
$phpVersion = htmlspecialchars(PHP_VERSION, ENT_QUOTES, 'UTF-8');
$unameSys = htmlspecialchars(php_uname('s'), ENT_QUOTES, 'UTF-8');
$unameRel = htmlspecialchars(php_uname('r'), ENT_QUOTES, 'UTF-8');
?>
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<title>Ubuntu PHP Service</title>
</head>
<body>
<h1>Ubuntu PHP Service</h1>
<ul>
  <li>PHP Version: <?php echo $phpVersion; ?></li>
  <li>System: <?php echo $unameSys . ' ' . $unameRel; ?></li>
  <li>Distribution: <?php echo $escapedOsName; ?></li>
</ul>
</body>
</html>
