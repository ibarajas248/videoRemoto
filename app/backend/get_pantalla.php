<?php
// Conexión a MySQL
$conexion = new mysqli("127.0.0.1", "root", "", "video", 3310);
if ($conexion->connect_error) {
    die(json_encode(["error" => "Conexión fallida: " . $conexion->connect_error]));
}

// Consultar valor de tipo 'pantalla'
$sql = "SELECT valor FROM accesos WHERE tipo = 'pantalla' LIMIT 1";
$resultado = $conexion->query($sql);

if ($fila = $resultado->fetch_assoc()) {
    echo json_encode(["valor" => $fila["valor"]]);
} else {
    echo json_encode(["valor" => null]);
}

$conexion->close();
?>
