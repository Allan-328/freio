# Freio

App inspirado no Brevent, com Material You e Shizuku. Código escrito do zero.

## Compilar
1. Abra a pasta no Android Studio (JDK 17, Android SDK 36) e aguarde o sync.
2. Run, ou `./gradlew assembleDebug` (se o wrapper estiver presente).
   APK em `app/build/outputs/apk/debug/`.

## Usar
1. Instale o Shizuku e inicie o serviço (depuração sem fio ou root).
2. Abra o Freio, toque em "Conectar" e autorize.
3. Marque os apps e toque em "Frear agora", ou ligue "Frear ao apagar a tela".

## Limitações
- Apps freados com "Forçar parada" não recebem notificações até serem abertos.
- "Standby" é mais leve, mas o Android pode reativar o app.
- A automação não volta sozinha após reiniciar: inicie o Shizuku e abra o Freio.
- Só lista apps instalados pelo usuário.
- Apps marcados são parados mesmo se estiverem tocando música ou navegando.
