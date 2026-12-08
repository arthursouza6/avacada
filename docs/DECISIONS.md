# Registro de Decisões de Arquitetura e Engenharia (docs/DECISIONS.md)
**Disciplina:** GAT108 — Automação Avançada (2026/2)  
**Projeto:** Fragmented Learning — Qualidade de Pavimento em Nó Ciberfísico de Borda  
**Discente:** Arthur Amaral Públio de Souza (`arthur.souza6@estudante.ufla.br`)  

Conforme a subseção **6.10** das diretrizes práticas da disciplina, este arquivo documenta de forma estruturada as decisões de arquitetura e engenharia tomadas ao longo do projeto.

---

## D-01 — Modelo de Domínio e Invariantes Imediatas (Fail-Fast)
- **Data:** 08/09/2026
- **Decisão:** Tipos imutáveis (`KinematicFix`, `VibrationSample`) implementados como `data class` em Kotlin com validações contratuais invariantes diretamente no bloco `init`.
- **Alternativas consideradas:** Classes mutáveis com *setters*; validações externas em serviços de aplicação; deixar validação a cargo dos consumidores.
- **Motivo:** Impede que amostras com física corrompida (ex.: velocidade negativa $v < 0$, acurácias $\le 0$ ou coordenadas fora de $[-90, 90]^\circ$) transitem pelo sistema. O erro é interceptado na fronteira de entrada.
- **Consequências:** Qualquer leitura espúria do hardware lança `IllegalArgumentException` imediatamente, simplificando os testes unitários (`ModelsTest.kt`) e garantindo que o buffer e o reconciliador só operem sobre dados válidos.
- **Decidido por:** Arthur Amaral Públio de Souza, em 08/09/2026.

---

## D-02 — Modelo de Acoplamento Físico e Reconciliação por MQP
- **Data:** 15/09/2026
- **Decisão:** Adoção da restrição física linear de suspensão $f(y) = a_z - k \cdot v = 0$ com $k = 0{,}5\text{ s}^{-1}$, propagação dinâmica de covariâncias ($V_r = \sigma^2_{az} + k^2\sigma^2_v$) e teste de hipótese Qui-Quadrado ($\gamma = r^2/V_r > 3{,}84$ para 95% de confiança) como detector de erro grosseiro.
- **Alternativas consideradas:** Reconciliação MQP cega sem detector de resíduo; filtro passa-baixas fixo; limiar estático em aceleração pura ($|a_z| > \text{limiar}$).
- **Motivo:** O MQP puro atuaria como um otimizador cego diante de um buraco real (+29,76 m/s² a 72 km/h), forçando o fechamento da equação física, atenuando a aceleração vertical e inflando artificialmente a velocidade (+24%), o que destruiria a evidência da anomalia. O teste Qui-Quadrado preserva o buraco intacto e ativa o alarme de erro grosseiro.
- **Consequências:** O sistema equilibra com perfeição a filtragem de ruído de sensor em asfalto normal e o alerta robusto em buracos reais, comprovado em `ReconcilerTest.kt`.
- **Decidido por:** Arthur Amaral Públio de Souza, em 15/09/2026.

---

## D-03 — Concorrência na Região Crítica e Buffer Circular
- **Data:** 22/09/2026
- **Decisão:** Buffer circular thread-safe baseado em `ArrayDeque<VibrationSample>` de capacidade fixa $N = 500$ amostras, protegido por exclusão mútua (`@Synchronized`), entregando cópias defensivas (`.toList()`).
- **Alternativas consideradas:** `ArrayList` dinâmico; `ConcurrentLinkedQueue`; canais sem buffer (*rendezvous channels*); `Mutex` de corrotinas.
- **Motivo:** Em operação a 20 Hz (72.000 amostras/hora), uma lista dinâmica geraria alocações e realocações contínuas, disparando coletas de lixo (*GC pauses*) e risco de `OutOfMemoryError`. O `ArrayDeque` garante complexidade de espaço $O(1)$ e tempo de inserção $O(1)$. As cópias defensivas blindam a thread de renderização da UI contra `ConcurrentModificationException`.
- **Consequências:** Estabilidade total comprovada em 10 rodadas consecutivas de estresse multithread com 10.000 inserções cada (`TrackRecordConcurrencyTest.kt`), com zero condições de corrida.
- **Decidido por:** Arthur Amaral Públio de Souza, em 22/09/2026.

---

## D-04 — Aquisição Periódica em Tempo Real e Mitigação do Doze Mode
- **Data:** 06/10/2026
- **Decisão:** Implementação de um `Foreground Service` com notificação persistente (`FOREGROUND_SERVICE_LOCATION`), vinculado a um `PowerManager.PARTIAL_WAKE_LOCK` e deadband de velocidade para semáforos ($v < 0{,}5\text{ km/h}$).
- **Alternativas consideradas:** `WorkManager` periódico; *Background Service* convencional; amostragem apenas enquanto a Activity estiver visível.
- **Motivo:** O Android desativa sensores e suspende a CPU minutos após o bloqueio da tela (*Doze Mode*). Apenas o *Foreground Service* com *Partial WakeLock* assegura que a amostragem a 20 Hz e a captura GNSS permaneçam ativas ininterruptamente em longas viagens rodoviárias.
- **Consequências:** Comprovada a coleta contínua de 26 minutos e 55 segundos (58.673 amostras consecutivas) com a tela do Samsung Galaxy Tab S9 desligada.
- **Decidido por:** Arthur Amaral Públio de Souza, em 06/10/2026.

---

## D-05 — Ensaio Reprodutível e Injeção Determinística de Falhas
- **Data:** 27/10/2026
- **Decisão:** Criação dos componentes `FaultInjector.kt` com semente pseudo-aleatória fixa (`seed = 42`) e `TelemetryReplay.kt` para reproduzir ensaios de campo com injeção controlada de perturbações (+0,5G, +1,0G, +2,0G).
- **Alternativas consideradas:** Testes apenas com dados sintéticos aleatórios; testes manuais sem semente; injeção de hardware.
- **Motivo:** Atende estritamente à Capacidade 5 da rubrica do GAT108, provando a curva de sensibilidade do reconciliador e garantindo que qualquer membro da banca consiga reproduzir bit a bit os resultados de detecção.
- **Consequências:** O teste automatizado `FaultInjectionTest.kt` valida que perturbações $\ge 0{,}5\text{G}$ violam $\chi^2 > 3{,}84$ com 100% de reproducibilidade em qualquer máquina.
- **Decidido por:** Arthur Amaral Públio de Souza, em 27/10/2026.

---

## D-06 — Soberania do Nó de Borda e Persistência Local via MediaStore
- **Data:** 28/10/2026
- **Decisão:** Gravação direta de telemetria em arquivos CSV estruturados na pasta pública `Downloads` do dispositivo através da API `MediaStore`, com histórico indexado no `SharedPreferences` e zero tráfego de rede para servidores em nuvem.
- **Alternativas consideradas:** Envio via MQTT/HTTP para servidor remoto; banco de dados SQLite/Room local; arquivos em diretório interno inacessível via USB.
- **Motivo:** Garante a topologia de nó de borda soberano e privacidade de dados (*edge crowdsensing* sem dependência de sinal 4G/5G). A gravação via `MediaStore` permite que o operador conecte o tablet via cabo USB ou abra o gerenciador de arquivos e copie diretamente os logs CSV para análise.
- **Consequências:** Os 11 ensaios de campo (359.084 amostras) foram persistidos e analisados de forma 100% autônoma no dispositivo.
- **Decidido por:** Arthur Amaral Públio de Souza, em 28/10/2026.

---

## D-07 — Instrumentação O(1), Análise RTA e Malha Térmica com Histerese (Cap. 6)
- **Data:** 02/12/2026
- **Decisão:** Instrumentação via `TaskProfiler` com estatísticas exatas de Welford ($O(1)$) e janela circular de percentis (P50, P95, P99), análise exata de escalonabilidade por Tempo de Resposta (RTA — Joseph & Pandya) em `SchedulabilityAnalyzer`, e malha fechada `ThermalController` com patamares 20→10→5→2 Hz e histerese de $-1{,}5^\circ\text{C}$.
- **Alternativas consideradas:** Medição pontual com `System.currentTimeMillis()` sem percentis; escalonamento apenas pelo limite suficiente de Liu & Layland; corte térmico sem histerese.
- **Motivo:** `currentTimeMillis()` tem resolução insuficiente para tarefas sub-milissegundo; Liu & Layland é conservador demais quando há tarefas com períodos distintos; e limiares sem histerese causam *chattering* na borda entre 38 °C e 42 °C.
- **Consequências:** As 7 tarefas do sistema (`T1`–`T7`) possuem $C_i$ médio/P99/máx medidos com dispersão e utilização total de apenas `1,83%` (WCET máx), com $R_i \ll D_i$ em todas as prioridades.
- **Decidido por:** Arthur Amaral Públio de Souza, em 02/12/2026.

---

## D-08 — Marcação Manual em Campo Estilo Waze (`GroundTruthMarker`)
- **Data:** 02/12/2026
- **Decisão:** Adição de painel rápido estilo Waze (`POTHOLE`, `SPEED_BUMP`, `ROUGH_PATCH`) com *lookback* de 2,0 s no `TrackRecord` para capturar o pico real de $|a_z|$ compensando o tempo de reação humana, gravando a 8ª coluna `manual_label` no CSV mantendo retrocompatibilidade com os 11 logs antigos de 7 colunas.
- **Alternativas consideradas:** Rotular apenas manualmente após o trajeto em planilhas; alterar o formato CSV quebrando o parser da AV1.
- **Motivo:** A rotulagem pós-viagem sem marca temporal precisa perde a localização exata das lombadas (principal fonte de falso positivo urbano). Manter retrocompatibilidade preserva os 359.084 registros da AV1.
- **Consequências:** Novas campanhas veiculares coletam *Ground Truth* humano sincronizado para validação supervisionada e separação entre lombadas e buracos.
- **Decidido por:** Arthur Amaral Públio de Souza, em 02/12/2026.

---

## D-09 — Aprendizado Online em Memória Constante O(1) e Política LFU-LRU (Cap. 7)
- **Data:** 03/12/2026
- **Decisão:** Uso do `OnlinePavementLearner` combinando agrupamento incremental geoespacial (máx. 64 trechos, raio 150 m, substituição **LFU-LRU**), Cadeia de Markov $6 \times 6$ para predição de próximo regime e filtro NLMS para a curva de asfalto bom $|\hat{a}_z|(v)$, com separação congelada em `2026-11-03` (`DatasetSplit.kt`).
- **Alternativas consideradas:** Evicção LRU pura; retenção completa do histórico de janelas; *k-means* em lote sobre todos os logs.
- **Motivo:** Medições mostraram que a evicção LRU pura expulsava os trechos urbanos recorrentes de Lavras da memória fixa quando o veículo percorria longos trechos rodoviários de passagem única. A política LFU-LRU preserva trechos revisitados em memória estritamente $O(1)$.
- **Consequências:** Validado fora da amostra nos 2 logs retidos congelados com `81,14%` e `70,57%` de acurácia Top-1 e até 10 trechos recorrentes re-identificados.
- **Decidido por:** Arthur Amaral Públio de Souza, em 03/12/2026.

---

## D-10 — Agente Substituível, Validador JSON Próprio e Cache Semântico (Cap. 8)
- **Data:** 03/12/2026
- **Decisão:** Contrato `DecisionEngine` desacoplando `PavementAgent` dos motores `LocalModelEngine` (MLP $8 \to 8\text{ ReLU} \to 4\text{ Softmax}$ treinado offline exclusivamente sobre os 9 logs de treino) e `RuleEngine` determinístico, protegidos por orçamento de latência (`25 ms`), `OutputValidator` com parser JSON próprio, abstenção por limiar (`declarar_evidencia_insuficiente`) e `SemanticDecisionCache` $O(1)$.
- **Alternativas consideradas:** Executar LLM GGUF pesado na thread principal; usar `org.json` nos testes JVM; omitir abstenção em sensores ruidosos.
- **Motivo:** Um modelo de linguagem de fronteira estouraria a parede térmica e o orçamento de latência no barramento de 50 ms; `org.json` exige stubs em testes unitários puros da JVM; e o Anexo G.8 exige abstenção segura em vez de alucinação sob evidência fraca.
- **Consequências:** Com o modelo desligado ou corrompido em execução, `PavementAgent` recua em < 0,1 ms para `RuleEngine` sem propagar exceções; o Cache Semântico reduz latência média em ~44% (`65 µs → 36,5 µs`).
- **Decidido por:** Arthur Amaral Públio de Souza, em 03/12/2026.

---

## D-11 — Cifra Autenticada AES-256-GCM, Keystore e SQLiteOpenHelper (Cap. 9)
- **Data:** 05/12/2026
- **Decisão:** Implementação de `AesGcmVault : Vault` com IV aleatório de 12 bytes por cifragem e tag GCM de 128 bits, chave protegida pelo `AndroidKeyStore` (`KeystoreKeyProvider`), e `EncryptedEventStore` sobre `SQLiteOpenHelper` cifrando individualmente coordenadas e notas sensíveis (`enc_sensitive_blob`), mantendo `android:allowBackup="false"`.
- **Alternativas consideradas:** SQLCipher (cifra do banco inteiro via biblioteca externa); AES-CBC sem autenticação; chave armazenada em `SharedPreferences`.
- **Motivo:** Conforme a Decisão 6.5 da disciplina, delegar a cifra a uma biblioteca externa esvazia a verificação da implementação AES-GCM; AES-CBC sem HMAC é vulnerável a adulteração; e `SharedPreferences` expõe chaves em backups ou acesso root.
- **Consequências:** Adulteração de 1 bit no blob dispara `AEADBadTagException`, IV nunca se repete e zero coordenadas/PII ficam em claro no SQLite.
- **Decidido por:** Arthur Amaral Públio de Souza, em 05/12/2026.

---

## D-12 — Frota Multi-Nó Offline via UDP LAN/Hotspot e Deriva SNTP (Cap. 9)
- **Data:** 05/12/2026
- **Decisão:** Transporte local `FleetWifiTransport` via datagramas UDP (porta `45678`, broadcast + unicast em ponto de acesso Wi-Fi sem internet/nuvem), cálculo de deriva $\theta = ((t_1 - t_0) + (t_2 - t_3))/2$ em `FleetNode.estimateClockOffsetMs` com seleção pelo menor RTT, e fusão espaço-temporal ponderada por $1/\sigma_{\text{GPS}}^2$ em `FleetCoordinator`.
- **Alternativas consideradas:** Broker MQTT em nuvem; Bluetooth Classic pareado 1-para-1; uso de timestamps brutos sem correção de deriva.
- **Motivo:** Nuvem viola a tese de soberania offline; Bluetooth dificulta topologia de 3+ veículos em malha dinâmica; e sem correção SNTP uma deriva de $\pm 10\text{ s}$ fragmenta um único buraco em alertas desconexos.
- **Consequências:** Em ensaios com 3 nós (tanto em simulação com deriva de +12,4 s / −8,6 s quanto via sockets UDP reais), a dispersão temporal colapsa de `20,57 s` para `0,95 s` (e `15,7 s → 17 ms` em localhost UDP), fundindo as observações em alerta único.
- **Decidido por:** Arthur Amaral Públio de Souza, em 05/12/2026.

---

## D-13 — Validação Cega, Experimento de Amdahl e Classificação TRL (Cap. 10)
- **Data:** 06/12/2026
- **Decisão:** Protocolo `BlindValidationRunner` executado estritamente sobre os 2 logs retidos congelados (`100.643` amostras), benchmark `AmdahlBenchmark` com 5 repetições por configuração (`1, 2, 4, 8` threads) comparando inferência sem vs. com Cache Semântico em micro-lotes estratificados, e avaliação conservadora **TRL 6** em `TrlAssessment`.
- **Alternativas consideradas:** Avaliar sobre logs de treino; rodar 1 única medição de speedup; reivindicar TRL 8/9 sem operação municipal contínua.
- **Motivo:** Garantir integridade estatística sem *data leakage*, quantificar dispersão real e responder objetivamente se o modelo agregou valor frente ao `RuleEngine` determinístico.
- **Consequências:** Comprovado ganho de Precisão (`45,21% → 76,74%`) e F1 (`62,26% → 86,84%`) no ensaio cego sem perda de Recall (`100%`), e redução de tempo absoluto via Cache Semântico alinhada à Lei de Amdahl.
- **Decidido por:** Arthur Amaral Públio de Souza, em 06/12/2026.
