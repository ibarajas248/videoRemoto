<?php
// Conexión a MySQL
$host = "127.0.0.1";
$port = 3310;
$user = "root";
$pass = "";
$db = "video"; // cambia esto

$conn = new mysqli($host, $user, $pass, $db, $port);
if ($conn->connect_error) {
    die(json_encode(["error" => "Conexión fallida: " . $conn->connect_error]));
}

// Obtener datos del cuerpo del POST (JSON)
$data = json_decode(file_get_contents("php://input"), true);

$tipo = $data['tipo'] ?? null;
$valor = $data['valor'] ?? null;

if (!$tipo || !$valor) {
    echo json_encode(["error" => "Faltan parámetros"]);
    exit;
}

// Preparar y ejecutar el UPDATE
$stmt = $conn->prepare("UPDATE accesos SET valor = ? WHERE tipo = ?");
$stmt->bind_param("ss", $valor, $tipo);

if ($stmt->execute()) {
    echo json_encode(["success" => true]);
} else {
    echo json_encode(["error" => $stmt->error]);
}

$stmt->close();
$conn->close();
?>
