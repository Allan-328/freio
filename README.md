# Freio

Gerenciador de apps em segundo plano, com Material You e Shizuku. Uso pessoal.

O APK é gerado pelo GitHub Actions e publicado em Releases.

## Como funciona
Um serviço do Shizuku verifica a cada 5 s os apps da lista Freio e aplica standby
e/ou parada forçada conforme as definições. Ele continua ativo com o app fechado,
até reiniciar o celular ou parar o Shizuku.

As regras estão em `Rules.kt`, com testes em `RulesTest.kt`.
