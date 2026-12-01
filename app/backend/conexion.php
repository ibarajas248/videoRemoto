<?php
$host = "127.0.0.1";
$port = 3310;
$user = "root";
$pass = "";
$db = "video"; // asegúrate que exista o cámbialo por una base de datos válida

$conn = new mysqli($host, $user, $pass, $db, $port);

if ($conn->connect_error) {
    die("Fallo la conexión: " . $conn->connect_error);
}
echo "Conexión exitosa";
?>
