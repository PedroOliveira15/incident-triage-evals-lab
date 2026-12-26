# Incidentes por partição do Kafka com Spring AI

[English](README.md) · [Medições do Kafka](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/84a377a8135ea6ec07c3b56ee39000baf279f660/docs/partitions/README.pt-BR.md) · [Política de offsets](../../src/main/java/dev/pedro/triage/PartitionTriage.java) · [Roteiro de verificação](../runbooks.md#queue_backlog-on-the-input-topic)

**Só depois de o Java conferir os offsets o modelo recebe uma descrição fixa do sintoma.** Em um grupo Kafka, uma réplica pode parar enquanto outra continua processando. O total do grupo esconde quais partições foram afetadas. O Qwen3 local sugeriu verificar a fila nos dois incidentes. As regras locais chegaram às mesmas decisões nas janelas gravadas.

## Duas observações ao vivo

| Réplica interrompida | Partições afetadas | Tempo até o Prometheus identificar ambas | Avaliação local em Java com Spring AI | Recomendação |
| --- | --- | ---: | ---: | --- |
| A | [P0 e P1](live-1.json) | 10,367 s | [6,045 s](live-1-qwen3.json) | `QUEUE_BACKLOG` |
| B | [P2 e P3](live-2.json) | 14,927 s | [7,306 s](live-2-qwen3.json) | `QUEUE_BACKLOG` |

O [laboratório Kafka](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/84a377a8135ea6ec07c3b56ee39000baf279f660/docs/partitions/README.pt-BR.md) mediu o intervalo entre a saída registrada no Docker e o primeiro alerta simultâneo das partições, com tráfego contínuo e um broker. Em cada queda o coletor solicitou uma decisão ao vivo quando o alerta e os offsets mais recentes coincidiam. O Java verificou a idade da amostra antes e depois de consultar o modelo. A avaliação inclui a inferência e exclui a inicialização da JVM. Os tempos não medem a entrega de uma notificação.

## O que as sete janelas demonstram

| Janela | Situação | Partições | Chamou cada mecanismo? | Sugestão |
| --- | --- | --- | --- | --- |
| 1 | Controle saudável A | Nenhuma | Não | `REVIEW` |
| 2 | Primeira janela elegível após a queda de A | P0 e P1 | Sim | `QUEUE_BACKLOG` |
| 3 | Recuperação após A | Nenhuma | Não | `REVIEW` |
| 4 | Controle saudável B | Nenhuma | Não | `REVIEW` |
| 5 | Primeira janela elegível após a queda de B | P2 e P3 | Sim | `QUEUE_BACKLOG` |
| 6 | Recuperação após B | Nenhuma | Não | `REVIEW` |
| 7 | Pausa de três segundos | Nenhuma | Não | `REVIEW` |

[Entradas](windows.json) · [Partições esperadas e tempos](summary.json) · [Regras](rules.json) · [Qwen3](qwen3.json) · [Testes das evidências](../../src/test/java/dev/pedro/triage/PublishedPartitionsTest.java)

Os dois mecanismos usaram os mesmos bytes. As duas janelas elegíveis descrevem o mesmo tipo de incidente com a mesma frase. **As regras foram suficientes neste exercício.** A comparação demonstra a integração, as condições para encaminhar uma janela e a redução dos dados enviados. Não estabelece a precisão geral do modelo. O [ensaio com 40 relatos](../../README.md#what-the-text-benchmark-shows) avalia outro problema. Em uma janela sem sinal, `routed=false` e `signal=NO_SIGNAL` indicam que não houve consulta nem recomendação específica. O valor `REVIEW` não dispara um chamado.

## Como o código decide

1. **Entrada.** A versão 2 aceita de 1 a 64 janelas, até 64 KiB, ou uma janela ao vivo pela entrada padrão. Cada janela contém `capturedAt` e três amostras em `samples`. Cada amostra traz o instante `at` em segundos, a disponibilidade `up` e os vetores `end` e `committed`, com uma posição para cada uma das quatro partições. O [leitor](../../src/main/java/dev/pedro/triage/TelemetryCli.java) rejeita chaves duplicadas, propriedades desconhecidas, conteúdo extra e tipos incompatíveis. A [versão 1](../telemetry/README.pt-BR.md) lê contadores do worker em outro comando.
2. **Critério.** Um offset ausente, uma coleta inválida, regressão ou posição impossível invalida a janela toda. Os intervalos devem ser de 4 a 6 s. O fim do log de uma partição deve avançar nos dois intervalos, a posição confirmada precisa permanecer igual e o atraso final deve chegar a pelo menos dez registros. O modelo não recebe offsets, números de partição, identificadores, alertas ou mensagens Kafka.
3. **Decisão.** O Java preserva as partições afetadas. O [Spring AI](../../src/main/java/dev/pedro/triage/OllamaRouter.java) chama o Ollama pela interface local. Usamos `qwen3:4b-instruct`, temperatura 0, semente 42 e saída estruturada. O digest do modelo foi `0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0`. O resultado pode mudar com outra versão ou máquina. Divergência, falha, saída inválida ou expiração mantêm `REVIEW`. Não há troca automática de mecanismo.
4. **Tempo.** `partitions` avalia cada janela na data da captura. `observe-partitions` usa o relógio da máquina. Se a última amostra tiver mais de dez segundos, uma sugestão específica fica bloqueada. Um arquivo antigo enviado como se fosse ao vivo será recusado para inferência. Uma falha do provedor gera saída com código diferente de zero.
5. **Limites.** Um lote demorado pode parecer uma parada. Um consumidor lento que continua confirmando posições pode passar despercebido. Partições ociosas não geram sinal. A revisão humana deve conferir o impacto e os efeitos no destino. A ferramenta não executa correções.

## Reproduza sem usar um modelo

Instale Git, JDK 21, Maven 3.9+ e PowerShell 7.4+. A primeira compilação baixa as dependências. Comece em uma pasta livre.

```sh
git clone https://github.com/PedroOliveira15/incident-triage-evals-lab.git
cd incident-triage-evals-lab
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
pwsh -NoProfile -File ./scripts/verify-partitions.ps1
```

Espere **85 testes**, `BUILD SUCCESS` e `7 windows | 2 calls | human review required`. Abra `target/partitions-rules.json`. Sem PowerShell, use `java -jar target/triage-lab.jar partitions rules docs/partitions/windows.json`. O script também confere os resultados com a referência após a classificação.

### Use Qwen3 localmente

Inicie um servidor Ollama local. Se usar uma porta própria, defina `TRIAGE_OLLAMA_PORT` com o número da porta. O processo dispensa credenciais de nuvem e serviços da AWS.

```sh
ollama pull qwen3:4b-instruct
pwsh -NoProfile -File ./scripts/verify-partitions.ps1 -Engine qwen3
```

Em `target/partitions-qwen3.json` confira o SHA-256 da entrada, o número de chamadas, as partições e a revisão humana. O script falha se o provedor estiver indisponível ou a decisão divergir da referência. A primeira inferência a frio pode levar mais tempo que a validade da amostra. Use essa reprodução para aquecer o modelo.

### Observe um controle e uma queda novos

Instale Python 3.10+ e inicie o Docker com contêineres Linux e Compose v2. Na raiz deste projeto, após compilar o JAR, use uma cópia nova do worker em `target`. O próximo `mvn clean` remove essa cópia descartável.

```sh
git clone https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab.git target/worker
git -C target/worker checkout --detach 84a377a8135ea6ec07c3b56ee39000baf279f660
pwsh -NoProfile -File ./target/worker/scripts/partitions.ps1 -Worker worker-b -SkipPause -TriageJar ./target/triage-lab.jar
```

Opte por `-TriageEngine qwen3` no último comando para usar o modelo aquecido. Sem essa opção o padrão são regras. Cada execução envia 90 segundos de tráfego sintético. O script interrompe somente o publicador descartável verificado. Procure 721 efeitos por execução, uma decisão `Live` e a pasta de resultados. No PowerShell, reproduza a coleta verificada mais recente dessa cópia nova.

```powershell
$run = Get-ChildItem -LiteralPath ./target/worker/target -Directory -Filter 'partitions-*' |
    Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'results.json') } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (!$run) { throw 'Nenhuma execução validada' }
pwsh -NoProfile -File ./scripts/verify-partitions.ps1 -Capture (Join-Path $run.FullName 'windows.json')
```

Espere `3 windows | 1 call` para um par. Para a série completa omita `-Worker worker-b -SkipPause`. O [CI](../../.github/workflows/ci.yml) compara os arquivos nos dois repositórios, executa uma nova integração com Kafka e regras e usa um servidor local simulado nos testes do adaptador. As medições reais do Qwen3 vieram da execução local.
