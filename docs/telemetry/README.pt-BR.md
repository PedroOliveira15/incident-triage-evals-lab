# Do Prometheus à triagem de incidentes com Spring AI

[English](README.md) · [Worker em Kotlin](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/tree/119d87d65c4d476b6d837aa654c8e4f10277ac97) · [Amostras](windows.json) · [Regras](rules.json) · [Qwen3](qwen3.json) · [Observação ao vivo](live-qwen3.json)

O Kafka aceitou uma leitura de rede, mas a gravação da confirmação no PostgreSQL falhou. Quando o Prometheus coletou os dados, a fila já estava vazia. Um contador guardou a evidência da falha. O sistema pediu análise humana porque os números eram insuficientes para atribuir a causa a um bloqueio no banco ou a um atraso de consumo.

## O que foi medido

Em 26 de dezembro de 2026 UTC, um broker Kafka, o worker, o PostgreSQL e o Prometheus rodaram em uma rede privada do Docker. As leituras e as falhas do serviço HTTP eram sintéticas. O [coletor](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/119d87d65c4d476b6d837aa654c8e4f10277ac97/scripts/prometheus_windows.py) selecionou seis janelas de três medições cada. Elas compartilham amostras e representam 12 coletas distintas.

| Janela | Evidência observada | Sugestão final | Consultou o modelo? |
| --- | --- | --- | --- |
| 1 | Quarentena estável em 1 | `REVIEW` | Não |
| 2 | Falhas de confirmação passaram de 0 para 1 com a fila já vazia | `REVIEW` | Não |
| 3 | Quarentena em 1 → 3 → 6 | `DEAD_LETTER` | Sim |
| 4 | Quarentena estável em 13 | `REVIEW` | Não |
| 5 | Timeouts do inventário em 0 → 0 → 2, sem outras falhas novas | `UPSTREAM_TIMEOUT` | Sim |
| 6 | Timeouts em 0 → 2 → 3 e quarentena em 13 → 13 → 14 | `REVIEW` | Não |

Na [reprodução registrada](qwen3.json), as duas análises com o Qwen3 levaram 16,209 s e 4,175 s. A primeira inclui o carregamento do modelo. As [regras locais](rules.json) levaram 4,626 ms e 0,731 ms. Ambos sugeriram os mesmos procedimentos. A amostra demonstra o funcionamento da integração e os casos em que ela se abstém. Ela é pequena demais para concluir que a IA melhora a precisão. O estudo anterior com [40 incidentes em texto](../evaluation.md) é uma avaliação separada.

Em outra execução, a [janela ao vivo](live-window.json) mostrou a quarentena em 1 → 2 → 5. O Spring AI consultou o Qwen3 uma vez e sugeriu `DEAD_LETTER` em **5,124 s**. A decisão exige análise humana. O [teste](../../src/test/java/dev/pedro/triage/PublishedMetricsTest.java) confirma que a mesma janela, vencida, recebe `STALE` sem nova chamada.

## Limites e interpretação

- O coletor exporta horários, indicadores de saúde, contadores, quantidade de pendências e idade da pendência mais antiga. Rótulos do Prometheus, equipamentos, endereços, mensagens Kafka e credenciais ficam fora da captura.
- A [política Java](../../src/main/java/dev/pedro/triage/MetricTriage.java) exige três coletas com intervalo de quatro a seis segundos. No modo ao vivo, a amostra mais recente pode ter até dez segundos no início da avaliação. Na reprodução, o instante salvo é a referência. O sistema se abstém quando os dados são ambíguos ou insuficientes.
- Um HTTP 503 isolado não comprova timeout. Uma fila de saída pendente também não determina o atraso de consumo do Kafka. Depois de tentativas esgotadas, a mesma leitura pode explicar tanto o timeout quanto a quarentena.
- Apenas sintomas recentes e isolados de quarentena ou timeout seguem para o mecanismo escolhido. O modelo recebe uma frase controlada sobre o sintoma e a variação do contador. Uma resposta divergente volta para revisão. O sistema não executa ações nem altera o worker.

## Baixar e reproduzir localmente

Instale Git, JDK 21, Maven 3.9+ e PowerShell 7.4+. Em uma pasta de projetos, execute os comandos abaixo. Pule os clones de repositórios que já existam.

```sh
git clone https://github.com/PedroOliveira15/incident-triage-evals-lab.git
cd incident-triage-evals-lab
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1
```

O resultado esperado é `6 windows | 2 engine calls | 4 guarded | human review required`. Veja `target/metrics-rules.json`. Para repetir com Spring AI, inicie o Ollama local e execute os comandos seguintes. O modelo requer cerca de 2,5 GB de download.

```sh
ollama pull qwen3:4b-instruct
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1 -Engine qwen3
```

O relatório fica em `target/metrics-qwen3.json`. A porta padrão é 11434 em loopback. Uma falha do provedor aparece no relatório e encerra o comando com erro.

## Gerar dados novos e testar ao vivo

Instale também o Docker com contêineres Linux e Compose. A partir da raiz deste laboratório, com o JAR já gerado, rode o bloco abaixo. Use o checkout apenas no clone novo.

```sh
git clone https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab.git ../ecs-kafka-enrichment-lab
git -C ../ecs-kafka-enrichment-lab checkout --detach 119d87d65c4d476b6d837aa654c8e4f10277ac97
pwsh -NoProfile -NonInteractive -File ../ecs-kafka-enrichment-lab/scripts/verify.ps1 -Monitoring Check -TriageJar ./target/triage-lab.jar
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1 -Capture ../ecs-kafka-enrichment-lab/target/triage-windows.json
```

O script do worker faz uma observação ao vivo, exporta seis janelas do Prometheus e remove os contêineres que criou. Acrescente `-TriageEngine qwen3` ao comando do worker e `-Engine qwen3` à reprodução para usar o modelo local. Consulte o relatório ao vivo em `target/observation-qwen3.json` do worker. No [modo interativo](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/119d87d65c4d476b6d837aa654c8e4f10277ac97/docs/telemetry.md#guia-em-português), digite `m` para analisar a última janela.

O [CI](../../.github/workflows/ci.yml) executa regras sobre dados gravados e novos, confere as evidências e testa o cliente Spring AI com um serviço local simulado. O Qwen3 real foi executado localmente. O teste dispensa credenciais AWS e serviços pagos.
