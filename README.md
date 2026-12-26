# Freio

Gerenciador de apps em segundo plano, com Material You e Shizuku. Uso pessoal.

O APK é gerado pelo GitHub Actions e publicado em Releases.

## Como funciona
Um serviço em primeiro plano verifica a cada 5 s os apps da lista Freio e aplica standby
e/ou parada forçada conforme as definições, com comandos enviados pelo Shizuku
(newProcess; o UserService não sobe em alguns aparelhos com Android 16).

As regras estão em `Rules.kt`, com testes em `RulesTest.kt`.
