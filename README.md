# CubeBridge

O S9 (root) finge ser uma **bridge Philips Hue** na LAN. A Echo descobre, e cada
"Alexa, liga o Cubo" roda um **comando root** no celular (hoje: um teste; depois: apertar o CubeTouch).

## Compilar
1. Crie um repositório no GitHub e suba estes arquivos (pasta `.github` inclusa).
2. Aba **Actions → Build APK** (roda sozinho no push). Baixe o artefato `CubeBridge-debug` → `app-debug.apk`.
   (Ou abra a pasta no Android Studio e rode `assembleDebug`.)

## Usar
1. Instale o APK no S9 e abra. Toque em **Iniciar serviço**; o KernelSU vai pedir root, conceda.
2. O app redireciona a porta 80 → 8283 com iptables (a Echo só descobre na 80) e escuta o SSDP na 1900.
3. Fale: **"Alexa, descobrir dispositivos"** (ou app Alexa → Dispositivos → + → tomada/luz → Philips Hue).
   Deve aparecer um dispositivo com o nome configurado (padrão "Cubo").
4. Fale: **"Alexa, liga o Cubo"**. O comando padrão grava uma linha em `/sdcard/cubebridge_test.txt`.
   Isso prova o caminho Alexa → S9.
5. Troque o comando no app pelo que realmente aciona o Cube e toque em **Salvar** / **Testar comando agora**.

O comando roda via `su -c` com a variável `STATE=on|off` definida antes.

## Testar sem a Alexa (de um PC na mesma rede)
```
curl http://IP_DO_S9/description.xml
curl http://IP_DO_S9/api/x/lights
curl -X PUT http://IP_DO_S9/api/x/lights/1/state -d '{"on":true}'
```

## Se a Alexa não achar
- Echo e S9 precisam estar na mesma sub-rede, sem "isolamento de clientes" no Wi-Fi.
- Diga "descobrir dispositivos" direto na Echo (não só pelo app).
- Veja o log do app: deve aparecer "busca SSDP de <IP da Echo>". Se não aparece, o multicast não chega ao S9.
- Parar o serviço remove a regra do iptables.

## Acionar o CubeTouch II direto por Bluetooth (BLE)
O app fala o protocolo Tuya BLE (o mesmo da integração ha_tuya_ble do Home Assistant). Precisa de 4 dados do Cube:

1. **Tuya IoT** (iot.tuya.com, conta gratuita) → *Cloud → Development → Create Cloud Project* (Smart Home; data center do seu país).
2. Na aba *Devices* do projeto → *Link App Account* → leia o QR com o app Smart Life (Eu → ícone de scan).
   Em *Service API* assine **IoT Core** e **Authorization Token Management**.
3. Ainda em *Devices* aparece o Cube. Copie o **Device ID**. Em *API Explorer* rode
   `GET /v1.0/devices/{device_id}` e copie `local_key` e `uuid` da resposta.
4. No app: marque **Usar BLE direto**, preencha device_id / local_key / uuid, deixe DP = 1,
   ligue a localização do celular e toque em **Escanear BLE** (o log mostra "BLE Tuya: AA:BB:...").
   Copie o MAC do Cube para o campo e toque em **Salvar** → **Testar BLE agora**.

Notas:
- O Cube aceita **uma conexão BLE por vez**: o S9 só conecta quando o Smart Life (em qualquer celular) não está conectado a ele.
- O S9 precisa ficar a poucos metros do Cube.
- No modo "clique" do CubeTouch (padrão), qualquer liga/desliga aperta o botão uma vez.

### Sem o Tuya IoT: local_key pelo root
Com o Smart Life instalado e logado (mesma conta) no S9: preencha só o **device_id** (Smart Life → Cube → Informações do dispositivo → "ID virtual")
e toque em **Procurar local_key no Smart Life (root)**. O app lê (somente leitura) os dados do Smart Life e mostra no log
`local_key candidata` e `uuid candidato`; se achar uma só, já preenche os campos. Cada candidata se confirma no **Testar BLE**
(o pairing só passa com a chave certa).
