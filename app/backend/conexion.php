<?php
$host = "localhost:3310"; // <--- puerto incluido
$user = "root";
$pass = "";
$db = "video"; // asegúrate que exista o cámbialo por una base de datos válida

$conn = new mysqli($host, $user, $pass, $db);

if ($conn->connect_error) {
    die("Fallo la conexión: " . $conn->connect_error);
}
echo "Conexión exitosa";
?>
