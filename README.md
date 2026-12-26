<div align="center">

<img src="docs/icone.svg" alt="Ícone do Exvent">

# Exvent

**Fecha os apps que insistem em ficar rodando em segundo plano.**

Android 8+ · Material You · usa o Shizuku, sem root

### [⬇️ Baixar o APK mais recente](../../releases/latest/download/Exvent.apk)

</div>

## O que ele faz

- 📋 Você escolhe os apps; o Exvent põe em standby e depois fecha quando você sai deles
- 🎵 Não fecha o que está na tela ou tocando mídia
- 🔔 Respeita downloads, backups e outros serviços com notificação
- ⚡ Botão "Fechar agora"
- 🚫 Desativa e reativa apps
- 🕘 Histórico e aviso quando um app volta sozinho várias vezes
- 🎨 Cores do seu papel de parede (Android 12+)

## Como instalar

1. Instale o [Shizuku](https://shizuku.rikka.app/) e inicie o serviço
2. Baixe e instale o `Exvent.apk`
3. Abra o Exvent, toque em **Conectar** e permita
4. Toque num app e ligue **Fechar automaticamente**

No Xiaomi/POCO, ative também o início automático e deixe a bateria "sem restrições". Depois de reiniciar o celular, inicie o Shizuku de novo.

## Código

Kotlin e Jetpack Compose, em [`app/src/main/java/dev/freio`](app/src/main/java/dev/freio):

| Arquivo | Parte |
|---|---|
| `Rules.kt` | As regras: quando pôr em standby ou fechar |
| `Engine.kt`, `EngineService.kt` | O motor em segundo plano |
| `Shell.kt` | Comandos pelo Shizuku |
| `Home.kt`, `AppSheet.kt` | Tela principal e ficha do app |

Cada envio ao GitHub roda os testes e publica um APK em [Releases](../../releases).

> Projeto pessoal em desenvolvimento. Use por sua conta e risco: fechar um app pode atrasar as notificações dele.

## Licença

Copyright (C) 2026 quicksunshin

Software livre sob a [GPL-3.0](LICENSE) ou posterior: pode usar, estudar, modificar e compartilhar. Quem distribuir uma versão modificada precisa abrir o código sob a mesma licença. Não há garantia.
