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
