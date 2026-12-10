# Crea tu clave de firma de Android. Se guarda FUERA del repositorio.
$ErrorActionPreference = 'Stop'
$dir = Join-Path $env:USERPROFILE 'MRNode-Firma'
$store = Join-Path $dir 'mrnode.p12'

if (Test-Path $store) { Write-Host "Ya existe una firma en $store. No se reemplaza."; exit 1 }

$keytool = (Get-Command keytool -ErrorAction SilentlyContinue).Source
if (-not $keytool) {
    $keytool = Get-ChildItem "$env:ProgramFiles\Eclipse Adoptium\*\bin\keytool.exe", "$env:ProgramFiles\Java\*\bin\keytool.exe", "$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe" -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $keytool) { Write-Host 'Falta Java. Instala el JDK 17 desde https://adoptium.net y vuelve a abrir este archivo.'; exit 1 }

function Read-Secret($text) {
    $s = Read-Host $text -AsSecureString
    [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))
}
$password = Read-Secret 'Inventa una contrasena (minimo 8, solo letras y numeros)'
if ($password -notmatch '^[A-Za-z0-9]{8,}$') { Write-Host 'La contrasena no cumple.'; exit 1 }
if ($password -cne (Read-Secret 'Repite la contrasena')) { Write-Host 'No coinciden.'; exit 1 }

New-Item -ItemType Directory -Force $dir | Out-Null
$env:MRNODE_PASS = $password
& $keytool -genkeypair -keystore $store -storetype PKCS12 -alias mrnode -keyalg RSA -keysize 4096 -validity 10000 -dname 'CN=Sebas Herrera, O=MRNode, C=CO' -storepass:env MRNODE_PASS
$code = $LASTEXITCODE
Remove-Item Env:\MRNODE_PASS
if ($code -ne 0) { Write-Host 'No se pudo crear la firma.'; exit 1 }

$base64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($store))
Set-Content -Path (Join-Path $dir 'KEYSTORE_BASE64.txt') -Value $base64 -NoNewline
Write-Host ''
Write-Host "Listo. Archivos en: $dir"
Write-Host 'Crea en GitHub los secretos KEYSTORE_BASE64 (contenido del .txt) y KEYSTORE_PASSWORD (tu contrasena).'
Write-Host 'Haz una copia de seguridad de esa carpeta y no la subas a ningun repositorio.'
explorer $dir
