# UNIVERSIDADE FEDERAL DE LAVRAS — UFLA
## Escola de Engenharia — Engenharia de Controle e Automação
### GAT108 — Automação Avançada (2026/2)
**Docente:** Prof. Dr. Arthur de Miranda Neto  
**Discente:** Arthur Amaral Públio de Souza (`arthur.souza6@estudante.ufla.br`)

---

# RELATÓRIO TÉCNICO FINAL — AVALIAÇÃO 2 (AV2)
## Fragmented Learning: Nó Ciberfísico de Borda para Qualidade de Pavimento (Capacidades 1 a 10)

---

## 1. Identificação
* **Projeto:** Qualidade de Pavimento (Análise Embarcada de Vibração Vertical, Velocidade GNSS e Anomalias da Via).
* **Discente:** Arthur Amaral Públio de Souza (`arthur.souza6@estudante.ufla.br`) — Modalidade: Individual.
* **Plataforma Alvo:** Samsung Galaxy Tab S9 (Snapdragon 8 Gen 2, 12 GB RAM, GNSS multifrequência, MEMS 3 eixos, Android SDK 36 / minSdk 24).
* **Repositório Git:** `https://github.com/arthursouza6/avacada` — branches de implementação mescladas em `main`: `cap-6` (`edce5e8`), `cap-7` (`e6dc2b3`), `cap-8` (`9dc11fd`), `cap-9` (`f10a52e`) e `cap-10` (`c4c4107`).

---

## 2. O que foi Implementado

O sistema evoluiu a base validada na AV1 (Capacidades 1–5: contratos *fail-fast* em `Models.kt`, reconciliação MQP + detector Qui-Quadrado em `Reconciler.kt`, buffer circular $O(1)$ com cópias defensivas em `TrackRecord.kt`, `ForegroundService` em `AcquisitionService.kt`, e injeção determinística de falhas em `FaultInjector.kt` / `TelemetryReplay.kt`) para a pilha completa de três camadas da **AV2 (Capacidades 6–10)**, além da coleta de verdade de campo em tempo real:

### 2.1. Capacidade 6 — Instrumentação, Escalonabilidade e Malha Térmica (`domain/profiling/`)
* **`TaskProfiler.kt`:** Instrumentador *thread-safe* em memória constante $O(1)$ utilizando algoritmo incremental de Welford (média e desvio padrão sem viés de arredondamento) e anel circular de capacidade fixa ($N=2000$) para cálculo de P50, P95, P99, máximo, *jitter* de chegada e contagem de violações de prazo.
* **`SchedulabilityAnalyzer.kt`:** Executor do teste exato de Tempo de Resposta por Prioridade Fixa (**RTA — Joseph & Pandya**), limite suficiente de Liu & Layland, cálculo de folga temporal (*slack*) e gerador automático de tabelas Markdown.
* **`ThermalController.kt` & `HardwareSensorManager.kt`:** Malha fechada a 1 Hz lendo temperatura/carga real via `ACTION_BATTERY_CHANGED` e reconfigurando a taxa do acelerômetro (`20 Hz → 10 Hz → 5 Hz → 2 Hz`) com histerese de $-1{,}5^\circ\text{C}$ e proteção de bateria ($\le 15\%$).
* **Marcação em Campo Estilo Waze (`GroundTruthMarker.kt` & `LogRecorder.kt`):** Painel rápido de um toque (`POTHOLE`, `SPEED_BUMP`, `ROUGH_PATCH`) com *lookback* de $2{,}0\text{ s}$ no `TrackRecord` para capturar o pico de aceleração compensando o tempo de reação humana, persistindo a 8ª coluna `manual_label` no CSV mantendo 100% de retrocompatibilidade com os 11 logs anteriores.

### 2.2. Capacidade 7 — Aprendizado Online em Memória Constante (`domain/learning/`)
* **`DatasetSplit.kt`:** Política formal congelada em **`2026-11-03`** segregando **9 logs de treino** (258.439 amostras) e **2 logs retidos congelados** (100.643 amostras: 1 urbano em Lavras e 1 rodoviário/chegada).
* **`OnlinePavementLearner.kt`:** Aprendizado contínuo sem retenção de histórico bruto: (i) agrupamento geoespacial incremental de até 64 trechos recorrentes (raio 150 m, política de substituição **LFU-LRU**), (ii) Cadeia de Markov $6 \times 6$ com suavização de Laplace prevendo o próximo regime da via e (iii) estimador linear online NLMS do perfil de asfalto bom $|\hat{a}_z|(v)$.

### 2.3. Capacidade 8 — Agente, Abstenção e Modelo Substituível (`domain/agent/`)
* **`AgentContracts.kt`:** Interface `DecisionEngine` e catálogo formal de 4 ferramentas, incluindo `declarar_evidencia_insuficiente` (Anexo G.8).
* **`OutputValidator.kt`:** Extrator e parser JSON próprio em Kotlin (imune a texto solto em torno do JSON e livre de stubs `org.json`), contabilizando taxa de saídas inválidas sem propagar exceções.
* **`RuleEngine.kt` & `LocalModelEngine.kt`:** Motor determinístico obrigatório (`RuleEngine`) e motor neural substituível (`LocalModelEngine`: MLP $8 \to 8\text{ ReLU} \to 4\text{ Softmax}$ treinado offline exclusivamente sobre os 9 logs de treino, com suporte a desligamento ao vivo e injeção de falhas).
* **`SemanticDecisionCache.kt` & `PavementAgent.kt`:** Cache semântico $O(1)$ (extensão Anexo G.8) acoplado ao laço do agente com orçamento de latência (`25 ms`), recuo seguro automático para o `RuleEngine` e fechamento da malha térmica na Camada 1.

### 2.4. Capacidade 9 — Criptografia Autenticada e Frota Multi-Nó (`domain/security/`, `domain/fleet/`, `data/`)
* **`Vault.kt`, `AesGcmVault.kt`, `KeystoreKeyProvider.kt` & `EncryptedEventStore.kt`:** Cifra AES-256-GCM com IV aleatório de 12 bytes por cifragem e tag de 128 bits, chave gerenciada pelo `AndroidKeyStore`, e persistência via `SQLiteOpenHelper` cifrando individualmente coordenadas GPS e notas (`enc_sensitive_blob`).
* **`FleetNode.kt`, `FleetCoordinator.kt` & `FleetWifiTransport.kt`:** Descoberta e troca de pacotes UDP locais em ponto de acesso Wi-Fi (porta `45678`, 100% offline), estimativa de deriva de relógio via aperto de mão SNTP de 4 timestamps (`@JvmStatic estimateClockOffsetMs`) e fusão espaço-temporal ponderada por $1/\sigma_{\text{GPS}}^2$ para 2, 3 ou mais nós.

### 2.5. Capacidade 10 — Validação Cega, Amdahl e TRL (`domain/evaluation/`) e Interface (`MainActivity.kt`, `ui/Av2DashboardPanels.kt`)
* **`BlindValidationRunner.kt`, `AmdahlBenchmark.kt` & `TrlAssessment.kt`:** Pipeline reproduzível avaliando as 4 métricas nos 2 motores sobre os dados retidos, medindo speedup com 5 repetições por configuração e classificando a maturidade tecnológica (TRL 6).
* **Painéis em Jetpack Compose:** Reorganização da UI nos 5 painéis operacionais (Operação + JSON/Switch do Agente + Waze, Eventos/SQLite Cifrado, Aprendizado, Desempenho/Térmica/Amdahl e Frota Multi-Nó).

---

## 3. Fundamentação Teórica e Justificativa de Alternativas Descartadas

### 3.1. Tempo Real, Mapeamento de Corrotinas e Escalonabilidade (Decisão 6.4 & Anexo F.2)
O aplicativo executa aquisição periódica a 20 Hz ($T_1=T_2=T_3=50\text{ ms}$, prazo $D_i=40\text{ ms}$) e tarefas de menor frequência (`T4` aprendizado a $1000\text{ ms}$, `T5` agente a $250\text{ ms}$, `T6`/`T7` esporádicas com intervalo mínimo $2000\text{ ms}$). Conforme a **Decisão 6.4**, corrotinas não são threads dedicadas: o coletor principal roda em `Dispatchers.Default` (pool limitado ao número de núcleos da CPU, $P=4$ no ambiente de ensaio e $P=8$ no Snapdragon 8 Gen 2), enquanto inferência com orçamento de tempo utiliza `SingleThreadExecutor` isolado (`PavementAgent-Inference`) e transporte UDP roda em `Dispatchers.IO`. **Alternativa descartada:** usar apenas o limite suficiente de Liu & Layland ($U \le n(2^{1/n}-1)$), que é conservador quando $D_i < T_i$; aplicou-se o teste exato **RTA** ($R_i^{(k+1)} = C_i + \sum_{j \in hp(i)} \lceil R_i^{(k)}/T_j \rceil C_j \le D_i$). Na malha térmica, **descartou-se** corte por limiar único sem histerese porque oscilações de $\pm 0{,}2^\circ\text{C}$ gerariam reconfigurações contínuas (*chattering*) no driver MEMS.

### 3.2. Aprendizado Embarcado sob Memória Constante e LFU-LRU (Anexo F.2)
Um ajuste em lote sobre todo o histórico exigiria armazenar dezenas de megabytes de coordenadas e viola o contrato da Camada 2 ($O(1)$). O preço da memória constante é o esquecimento controlado quando novos locais excedem `maxSegments = 64`. Durante os ensaios com os 9 logs de treino (2 urbanos em Lavras seguidos por 7 rodoviários), **descartou-se a política LRU pura** porque os segmentos de passagem única na rodovia expulsavam da tabela os trechos recorrentes de Lavras; a troca por **LFU-LRU** preservou os locais revisitados e permitiu re-identificar **10 trechos** no trajeto urbano retido. A separação foi congelada em `2026-11-03` antes de qualquer ajuste do MLP para impedir *data leakage*.

### 3.3. Modelos na Borda, Agente Substituível e Abstenção (Anexo F.2 & G.8)
O modelo não pode entrar na malha crítica de 50 ms porque inferência neural e *prefill* apresentam cauda longa de latência e risco de saída malformada. Adotou-se um **MLP compacto ($8\times 8\times 4$)** offline em Kotlin atrás da interface `DecisionEngine`, **descartando** um LLM GGUF multi-bilhão que saturaria a parede térmica/memória sem ganho para séries numéricas de 20 Hz. O `OutputValidator` exige JSON balanceado e parâmetros dentro do domínio porque modelos compactos podem emitir chaves incompletas ou ferramentas inexistentes. Quando há baixa acurácia do acelerômetro (`<= 1`) ou incerteza GNSS elevada (`> 2,5 m/s`), aciona-se `declarar_evidencia_insuficiente`: no trânsito real, abster-se evita despachar equipes de manutenção por ruído de sensor. Ressalta-se que a abstenção implementada é **por limiar heurístico/Softmax**, distinta da **predição conforme** com garantia estatística de cobertura (*distribution-free*) descrita por Angelopoulos & Bates (2021) e citada no Anexo G.8.

### 3.4. Segurança, Frota Multi-Nó e Lei de Amdahl (Anexo F.2)
Na persistência cifrada (**Decisão 6.5**), **descartou-se** o uso de bibliotecas de banco cifrado integral (como SQLCipher) porque delegar a cifra esvazia a verificação da implementação AES-GCM com IV variável. Na frota, **descartou-se** assumir relógios sincronizados por rede celular/NTP externo, pois veículos operando *offline* acumulam deriva independente; aplicou-se o estimador SNTP de 4 instantes ($t_0, t_1, t_2, t_3$) filtrando pelo menor RTT. Na Lei de Amdahl, o **Cache Semântico** (Bang, 2023; Anexo G.8) elimina o *prefill* serial em consultas repetidas, reduzindo o tempo absoluto do lote; ao mesmo tempo, encolher a parcela paralela pesada aumenta o peso relativo das barreiras seriais de coordenação, explicando por que a fração paralelizável estimada difere entre configurações.

---

## 4. Evidências Experimentais (Seção 10.3 AV2)

Todos os números abaixo são reproduzíveis via `./gradlew testDebugUnitTest` e exportados em `concerns/av2_evidence.json` pelo teste `Av2FullEvidenceTest.kt`.

### 4.1. Tabela de Tarefas, Escalonabilidade RTA e Malha Térmica (Capacidade 6)

| Tarefa | Prio | $T_i$ (ms) | $D_i$ (ms) | $C_i$ médio ± dp (ms) | P95 (ms) | P99 (ms) | $C_i$ máx (ms) | Jitter máx (ms) | $U_i$ (%) | $R_i$ (ms) | Folga (ms) | Escalonável? |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `T1`: Buffer Circular $O(1)$ | 1 | 50,0 | 40,0 | 0,0006 ± 0,0015 | 0,0022 | 0,0044 | 0,0495 | 39,000 | 0,099% | **0,0495** | 39,9505 | **SIM** |
| `T2`: Reconciliação MQP + $\chi^2$ | 2 | 50,0 | 40,0 | 0,0004 ± 0,0007 | 0,0012 | 0,0035 | 0,0157 | 39,000 | 0,031% | **0,0652** | 39,9348 | **SIM** |
| `T3`: Serialização CSV | 3 | 50,0 | 40,0 | 0,0065 ± 0,0080 | 0,0155 | 0,0447 | 0,2363 | 39,000 | 0,473% | **0,3015** | 39,6985 | **SIM** |
| `T5`: Agente Decisão/Cache | 4 | 250,0 | 100,0 | 0,0363 ± 0,1012 | 0,2573 | 0,3932 | 2,5645 | 239,000 | 1,026% | **2,8660** | 97,1340 | **SIM** |
| `T4`: Aprendizado Online $O(1)$ | 5 | 1000,0 | 200,0 | 0,0018 ± 0,0193 | 0,0050 | 0,0224 | 1,3405 | 989,000 | 0,134% | **4,2066** | 195,7934 | **SIM** |
| `T6`: Cifra AES-256-GCM | 6 | 2000,0 | 200,0 | 0,6163 ± 0,1756 | 0,9760 | 0,9760 | 0,9760 | 26704,000 | 0,049% | **5,1825** | 194,8175 | **SIM** |
| `T7`: Fusão Frota Multi-Nó | 7 | 2000,0 | 500,0 | 0,1893 ± 0,0631 | 0,3362 | 0,3362 | 0,3362 | 26704,000 | 0,017% | **5,5187** | 494,4813 | **SIM** |

* **Conclusão de Escalonabilidade:** Utilização total de **$U = 1{,}8285\%$** (base WCET máximo medido; **$0{,}3303\%$** na base P99), largamente inferior ao limite suficiente de Liu & Layland ($72{,}86\%$ para $n=7$) e aprovada pelo teste exato RTA com $R_i \le D_i$ e zero *deadline misses* em todas as 5.000 amostras reais. Nota-se que o *jitter* elevado de `T6` e `T7` (`26.704 ms`) decorre de sua natureza esporádica (disparadas apenas quando um buraco ocorre, com $T_{\text{mín}}=2000\text{ ms}$).

![Figura 6: Malha Térmica com Histerese e Escalonabilidade RTA das 7 Tarefas](docs/figuras/av2_fig6_malha_termica_rta.png)
*Figura 6: (a) Curva da malha térmica fechada mostrando a redução adaptativa de frequência (`20 → 10 → 5 → 2 Hz`) com histerese de $-1{,}5^\circ\text{C}$ no resfriamento; (b) Tempo de resposta calculado $R_i$ frente ao prazo $D_i$ para as 7 tarefas.*

### 4.2. Aprendizado Online O(1) e Predição Fora da Amostra (Capacidade 7)
Após treino exclusivo sobre os **9 logs congelados** (`258.439` amostras, `3.057` janelas fechadas, ocupação constante `64/64` segmentos), o modelo foi congelado e avaliado nos **2 logs retidos** (data de congelamento: **`2026-11-03`**):

| Conjunto Retido (Fora da Amostra) | Janelas Avaliadas | Acurácia Top-1 Próx. Estado | MAE ($\|a_z\|$) | RMSE ($\|a_z\|$) | Trechos Revisitados | Memória $O(1)$ |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| `pavement_log_20261024_165517.csv` (Urbano Lavras) | 1.177 | **81,14%** | 0,3342 m/s² | 0,5342 m/s² | **10** | 64/64 (Sim) |
| `pavement_log_20261030_192954.csv` (Rodov./Chegada) | 418 | **70,57%** | 0,3089 m/s² | 0,4398 m/s² | **1** | 64/64 (Sim) |

![Figura 7: Trechos Recorrentes Descobertos em Memória Constante e Predição em Dados Retidos](docs/figuras/av2_fig7_aprendizado_trechos.png)
*Figura 7: (a) Principais trechos urbanos descobertos em Lavras/MG com qualidade emergente; (b) Acurácia preditiva Top-1 de próximo regime e erro médio absoluto (MAE) obtidos nos dois conjuntos retidos congelados.*

### 4.3. Catálogo de Ferramentas, Saída Inválida, Abstenção e Recuo Seguro (Capacidade 8)

| Ferramenta (`tool`) | Parâmetros Obrigatórios | Restrições de Validação | Finalidade |
| :--- | :--- | :--- | :--- |
| `emitir_alerta_buraco` | `severity, confidence, reason` | `severity ∈ {LOW, MEDIUM, HIGH}`, `confidence ∈ [0,1]` | Alerta anomalia severa corroborada por vibração, velocidade e $\chi^2$. |
| `manter_monitoramento_normal` | `confidence, reason` | `confidence ∈ [0,1]`, `reason ≠ ""` | Mantém operação nominal dentro do envelope aprendido. |
| `reconfigurar_amostragem` | `target_period_ms, confidence, reason` | `target_period_ms ∈ {50, 100, 200, 500}`, `confidence ∈ [0,1]` | Fecha malha reconfigurando taxa da Camada 1. |
| `declarar_evidencia_insuficiente` | `confidence, reason` | `confidence ∈ [0,1]`, `reason ≠ ""` | Abstenção segura sob corroboração fraca ou sensor ruidoso (Anexo G.8). |

* **Taxa de saída inválida sobre 120 decisões (`PavementAgentTest.kt`):** Em `101` saídas nominais e `19` injeções adversas (JSON quebrado, ferramenta inventada, `severity` inválida, `target_period_ms` fora do domínio, confiança $>1$), o `OutputValidator` rejeitou **100% das 19 inválidas (`15,83%` do lote)** sem propagar exceções.
* **Log de Recuo Seguro e Abstenção em Ação (`PavementAgentTest.kt`):**
```text
#1 | motor=LocalModelEngine(MLP-8x8x4) | fallback=false | tool=emitir_alerta_buraco        | motivo_fb=-
#2 | motor=RuleEngine                  | fallback=true  | tool=emitir_alerta_buraco        | motivo_fb=Modelo removido em execução (primaryEngine == null)
#3 | motor=RuleEngine                  | fallback=true  | tool=emitir_alerta_buraco        | motivo_fb=Saída JSON inválida rejeitada pelo OutputValidator
#4 | motor=RuleEngine                  | fallback=true  | tool=emitir_alerta_buraco        | motivo_fb=Ferramenta desconhecida: 'acionar_freio_automatico'
#5 | motor=RuleEngine                  | fallback=true  | tool=emitir_alerta_buraco        | motivo_fb=Falha no motor primário (RuntimeException)
#6 | motor=RuleEngine                  | fallback=true  | tool=emitir_alerta_buraco        | motivo_fb=Orçamento de latência excedido (> 25ms)
#7 | motor=RuleEngine                  | fallback=true  | tool=reconfigurar_amostragem     | motivo_fb=Modelo pausado pela malha térmica (Quente)
ABSTENÇÃO | LocalModel: {"tool":"declarar_evidencia_insuficiente","confidence":0.9987,"reason":"MLP local classificou evidência como insuficiente (acurácia=1, ±3.8 m/s)."}
```

### 4.4. Segurança em Repouso e Frota Multi-Nó (Capacidade 9)
* **Amostra Cifrada vs. Decifrada (`AesGcmVault` + `EventSensitivityCodec`, `125 bytes`):**
  * **Cifrado #1 (IV 12B):** `IV = 95d8ad2aefa4f7febbbc5792` | `Blob = 95d8ad2aefa4f7febbbc57923c44d4b5a712bca3fecadd3e...` (zero dígitos de latitude/longitude em claro).
  * **Cifrado #2 (mesmo dado, IV distinto):** `IV = 32864df10581f84ed89b71e1` | Tag GCM rejeita adulteração de 1 bit com `AEADBadTagException`.
  * **Decifrado em memória:** `{"lat":-21.23256,"lon":-44.99530,"note":"Buraco Av. Padre Dehon","engine":"LocalModelEngine"}`.
  * **Prova em estrada real (07/12/2026):** durante os 160,42 km contínuos, **119 alertas reais** (`78 MEDIUM`, `29 LOW`, `12 HIGH`) foram cifrados ao vivo no `AndroidKeyStore` com **119/119 IVs únicos** (`133–193 bytes`).
* **Modelo de Ameaça (`docs/THREAT_MODEL.md`):** Protege coordenadas e notas pessoais (LGPD) em repouso via `SQLiteOpenHelper` + `AndroidKeyStore` (`allowBackup="false"`), mantendo apenas `timestamp_ms`, `node_id`, `severity` e $\chi^2$ em claro para consulta operacional; reconhece-se explicitamente que pacotes UDP intra-frota trafegam em claro na LAN dedicada (risco residual A6 documentado).

**Tabela da Frota — Pares Sincronizados e Deriva de Relógio Medida (SNTP 4 Timestamps):**

| Nó da Frota | Endpoint (UDP `45678`) | Deriva Estimada $\theta$ (ms) | RTT Mín. (ms) | Papel / Status |
| :--- | :--- | :---: | :---: | :--- |
| `TabS9-Principal` | Local (`:45678`) | `0 ms` | — | Coordenador local |
| `Veiculo-02` | `192.168.43.102:45678` | **`+12.420 ms`** | `12 ms` | Sincronizado (SNTP) |
| `Veiculo-03` | `192.168.43.103:45678` | **`-8.650 ms`** | `18 ms` | Sincronizado (SNTP) |

**Tabela da Frota — Evento Fundido Multi-Nó (Antes vs. Depois da Correção de Deriva):**

| Cenário de Ensaio | Nós Corroborantes | Dispersão Bruta (Antes) | Dispersão Corrigida (Depois) | Distância Máx. | Resultado da Fusão |
| :--- | :---: | :---: | :---: | :---: | :--- |
| Cenário 3 Nós (`FleetCoordinator`) | 3 (`TabS9`, `Veiculo-02`, `Veiculo-03`) | `20.570 ms` | **`950 ms`** | `9,35 m` | **1 alerta único `HIGH`** |
| UDP Real Loopback (`SecurityAndFleetTest`) | 3 (`Node-TabS9`, `Node-Moto2`, `Node-Carro3`) | `15.697 ms` | **`16 ms`** | `6,94 m` | **1 alerta único `HIGH`** |

![Figura 9: Alinhamento Temporal por Deriva SNTP e Fusão Multi-Nó](docs/figuras/av2_fig9_frota_deriva_fusao.png)
*Figura 9: (a) Correção dos timestamps de 3 veículos via estimador SNTP de 4 timestamps; (b) Queda da dispersão temporal de 20,57 s (fora da janela de fusão) para 0,95 s (evento único fundido).*

### 4.5. Ensaio Cego, Lei de Amdahl e Classificação TRL (Capacidade 10)

**Tabela Comparativa do Ensaio Cego (`N = 100.643` amostras retidas, `3.194` janelas de 500 ms, congelamento `2026-11-03`, `seed = 2026`):**

| Motor Avaliado | TP | FP | TN | FN | Abstenções | Acurácia | Precisão | Recall | F1-Score | Latência Média | Saída Inválida |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `RuleEngine` (Determinístico) | 99 | 120 | 2.975 | 0 | 147 | 96,24% | 45,21% | **100,00%** | 62,26% | 0,0394 ms | 0,00% |
| `LocalModelEngine` (MLP sem Cache) | 99 | 30 | 3.065 | 0 | 37 | 99,06% | 76,74% | **100,00%** | 86,84% | 0,0651 ms | 0,00% |
| `LocalModelEngine` (MLP + Cache Semântico) | 99 | 29 | 3.066 | 0 | 38 | **99,09%** | **77,34%** | **100,00%** | **87,22%** | **0,0365 ms** | 0,00% |

* **O modelo agregou valor?** **Sim, com evidência quantitativa clara.** Embora o `RuleEngine` já atinja `100%` de Recall, sua regra estática gera `120` falsos positivos em oscilações urbanas (`Precisão = 45,21%`). O `LocalModelEngine` (treinado exclusivamente nos 9 logs de treino) reduziu os falsos positivos em **75%** (`120 → 30`), elevando a **Precisão em `+31,53 pp`** e o **F1-Score em `+24,58 pp`** (`62,26% → 86,84%`), enquanto o **Cache Semântico** (`45,12%` de *hit rate*) reduziu a latência média de `65,1 µs` para `36,5 µs` (abaixo do próprio `RuleEngine`).

![Figura 8: Comparativo das Quatro Métricas e Latência no Ensaio Cego](docs/figuras/av2_fig8_ensaio_cego_motores.png)
*Figura 8: Comparativo direto entre o motor determinístico e o motor neural (com e sem cache semântico) sobre os 2 logs retidos congelados.*

**Experimento da Lei de Amdahl (`Lote = 1.200` amostras estratificadas, `5 repetições` por configuração, `4 núcleos` físicos):**

| Threads ($N$) | Sem Cache — Tempo ± DP (ms) | Sem Cache — Speedup ± DP | Com Cache — Tempo ± DP (ms) | Com Cache — Speedup ± DP |
| :---: | :---: | :---: | :---: | :---: |
| 1 | 151,31 ± 4,84 (145,6–156,4) | 1,001× ± 0,032 | **132,10 ± 1,90** (129,7–134,4) | 1,000× ± 0,014 |
| 2 | 88,88 ± 2,29 (86,1–91,8) | 1,703× ± 0,044 | **80,30 ± 2,07** (78,5–83,7) | 1,646× ± 0,042 |
| 4 | 60,40 ± 2,47 (58,6–64,7) | **2,508× ± 0,098** | 70,13 ± 1,02 (68,5–71,1) | 1,884× ± 0,028 |
| 8 | 61,85 ± 3,20 (59,0–66,2) | 2,452× ± 0,124 | **54,95 ± 1,39** (52,7–56,4) | **2,405× ± 0,062** |

* **Fração paralelizável estimada ($p$):** Sem Cache **$p = 71{,}60\%$** ($s = 28{,}40\%$, $R^2 = 0{,}8726$); Com Cache **$p = 66{,}20\%$** ($s = 33{,}80\%$, $R^2 = 0{,}9665$). O Cache Semântico reduz o tempo absoluto de 1 thread (`151,3 → 132,1 ms`) ao evitar *prefill* e inferência em estados repetidos; como resultado, o custo serial fixo de consulta/barreira passa a representar parcela ligeiramente maior do tempo restante ($s: 28{,}4\% \to 33{,}8\%$), validando empiricamente a previsão da Lei de Amdahl.

![Figura 10: Curvas de Speedup pela Lei de Amdahl com Dispersão de 5 Repetições](docs/figuras/av2_fig10_amdahl_speedup.png)
*Figura 10: (a) Speedup medido (média ± DP de 5 repetições) vs. ajuste teórico de Amdahl; (b) Tempo absoluto de lote demonstrando redução pela combinação de paralelismo e cache semântico.*

**Classificação TRL Justificada Nível a Nível (Nível Atual: TRL 6):**

| Nível | Definição | Status | Evidência Concreta / Lacuna para Próximo Nível |
| :---: | :--- | :---: | :--- |
| **TRL 1** | Princípios básicos formulados | **Atingido** | Restrição física $a_z - k v = 0$, propagação de covariâncias e tese de borda soberana. |
| **TRL 2** | Conceito tecnológico formulado | **Atingido** | `PROPOSAL.md` especificando arquitetura de 3 camadas e 10 capacidades. |
| **TRL 3** | Prova de conceito experimental | **Atingido** | Testes determinísticos `ModelsTest`, `ReconcilerTest` e `FaultInjectionTest` (`seed=42`). |
| **TRL 4** | Validação em laboratório | **Atingido** | Suíte JVM validando `TrackRecord` (10× corrida), `TaskProfiler`, `OnlinePavementLearner`, `PavementAgent` e `AesGcmVault`. |
| **TRL 5** | Validação em ambiente relevante | **Atingido** | **715.365 amostras reais** (359.084 AV1 + 356.281 da campanha de 160,42 km em 07/12), dados retidos (`2026-11-03`), ensaio cego e UDP multi-nó. |
| **TRL 6** | Protótipo demonstrado em ambiente relevante | **ATUAL** | APK completo no Galaxy Tab S9 operando **2h01m / 160,42 km contínuos** com Foreground Service, Keystore (119 alertas cifrados), botão Waze, malha térmica e frota Wi-Fi. |
| **TRL 7** | Operação contínua em ambiente real | *Pendente* | Requer campanha multi-semana em frota municipal, DTLS/HMAC no canal UDP (A6) e correlação com laudos visuais da prefeitura. |
| **TRL 8** | Sistema completo e homologado | *Pendente* | Requer suporte antivibração padronizado, calibração por classe veicular e auditoria formal de segurança. |
| **TRL 9** | Missão operacional plena | *Pendente* | Requer integração rotineira a contratos de recapeamento e SLA de operação pública. |

### 4.6. Campanha Longitudinal de Validação Externa em Campo (160,42 km — 07/12/2026)
Para comprovar a generalização real do sistema completo 35 dias após o congelamento (`2026-11-03`) e **sem qualquer retreinamento**, realizou-se uma campanha contínua no trajeto região de Divinópolis → Lavras/MG (`concerns/logs_campo/pavement_log_20261207_083634.csv`, `08:36–10:37`):

* **Estabilidade de Aquisição e Segurança:** `160,42 km` contínuos (`2h00m57s`), `356.281` amostras MEMS (`49,1 Hz`, `dt` mediano `20 ms`, P99 `25 ms`, `100%` acurácia `3`), `7.011` fixes GPS sem saltos (`0` picos $>150\text{ km/h}$, máxima `119,2 km/h`) e **119 alertas reais cifrados** em AES-256-GCM com **119/119 IVs únicos**.
* **Correlação do Botão Waze (`manual_label`):** em **4 das 5 marcações humanas** registradas durante a viagem (3 lombadas e 2 trechos irregulares, entre `23` e `100 km/h`), o agente já havia detectado e cifrado o impacto **2,0 a 4,6 s antes do toque humano**, validando o *lookback* do `GroundTruthMarker`.
* **Necessidade das 3 Camadas em Rodovia (`14.382` janelas de 500 ms, 80,1% rodovia):** o MQP puro ($\chi^2 > 5{,}99$) gerou `90,4%` de falsos positivos (`12.905` janelas; `F1 = 1,5%`); o `RuleEngine` reduziu FPs em `98,5%` (`198` FP; `F1 = 49,4%`); e o **`LocalModelEngine` congelado** atingiu **`F1 = 80,1%`** (`56` FP, **Recall `100%`** em `113/113` choques severos, `55,13%` *cache hit*).
* **Generalização do Aprendizado Online $O(1)$ (`7.143` janelas de 1 s):** atingiu **`83,75%` de Acurácia Top-1** e **`MAE = 0,213 m/s²`**, re-identificando **`49/64` trechos congelados** da AV1 na chegada a Lavras sem violar o teto de memória constante.

![Figura 11: Mapa e Perfil de Velocidade/Vibração da Campanha Real de 160,42 km](docs/figuras/av2_fig11_viagem_160km_mapa_perfil.png)
*Figura 11: Trajeto contínuo de 160,42 km em 07/12/2026 com 356.281 amostras, 7.011 fixes GPS sem saltos, 5 marcações Waze e 119 alertas cifrados ao vivo no Galaxy Tab S9.*

![Figura 12: Validação Externa das 3 Camadas e Aprendizado O(1) na Viagem de 160,42 km](docs/figuras/av2_fig12_viagem_160km_validacao_camadas.png)
*Figura 12: Comparativo externo das 3 camadas em rodovia (MQP puro vs. RuleEngine vs. MLP congelado) e generalização do aprendizado O(1) 35 dias após o congelamento.*

---

## 5. Integração

* **Operação 100% Autocontida:** O sistema executa integralmente sem servidores em nuvem, consumindo apenas hardware local (GNSS, MEMS, Bateria, `AndroidKeyStore`) e Wi-Fi LAN UDP opcional entre nós da própria frota.
* **Fakes e Componentes Substitutos Declarados:** Para viabilizar testes determinísticos na JVM sem hardware Android físico ou múltiplos veículos em pista durante a suíte automatizada, declaram-se explicitamente: (i) chave AES-256 efêmera em `KeystoreKeyProvider` apenas quando `AndroidKeyStore` não está disponível (ex.: JVM de CI/desktop); (ii) troca UDP em *loopback* (`SecurityAndFleetTest.kt`), cenário sintético determinístico (`FleetCoordinator.runThreeNodeDemoScenario`) e cliente auxiliar `concerns/fleet_peer_node.py` para ensaios multi-nó; (iii) ajuste offline dos pesos do `LocalModelEngine` realizado exclusivamente sobre os 9 logs congelados de treino; e (iv) referência física multi-amostra na Tabela 4.5 para os 2 logs retidos da AV1 que precederam a introdução da coluna `manual_label`.

---

## 6. Autoria por Integrante

* **Discente:** Arthur Amaral Públio de Souza (`arthur.souza6@estudante.ufla.br`) — Modalidade Individual.
* **Classes, Módulos e Commits Correspondentes na AV2:**
  * *Capacidade 6 (`cap-6`, commit `edce5e8`):* `TaskProfiler.kt`, `SchedulabilityAnalyzer.kt`, `ThermalController.kt`, `HardwareSensorManager.kt` (reconfiguração dinâmica e telemetria de bateria/temperatura), `GroundTruthMarker.kt`, `LogRecorder.kt` (`manual_label` estilo Waze), `ProfilingAndSchedulabilityTest.kt` e `GroundTruthMarkerTest.kt`.
  * *Capacidade 7 (`cap-7`, commit `e6dc2b3`):* `DatasetSplit.kt`, `OnlinePavementLearner.kt` (LFU-LRU $O(1)$, Cadeia de Markov $6\times 6$, NLMS) e `OnlinePavementLearnerTest.kt`.
  * *Capacidade 8 (`cap-8`, commit `9dc11fd`):* `AgentContracts.kt`, `OutputValidator.kt`, `RuleEngine.kt`, `LocalModelEngine.kt`, `SemanticDecisionCache.kt`, `PavementAgent.kt` e `PavementAgentTest.kt`.
  * *Capacidade 9 (`cap-9`, commit `f10a52e`):* `Vault.kt`, `AesGcmVault.kt`, `KeystoreKeyProvider.kt`, `EventSensitivityCodec.kt`, `EncryptedEventStore.kt` (`SQLiteOpenHelper`), `FleetNode.kt`, `FleetCoordinator.kt`, `FleetWifiTransport.kt`, `concerns/fleet_peer_node.py`, `docs/THREAT_MODEL.md` e `SecurityAndFleetTest.kt`.
  * *Capacidade 10 & UI (`cap-10`, commit `c4c4107`):* `BlindValidationRunner.kt`, `AmdahlBenchmark.kt`, `TrlAssessment.kt`, `Engine.kt`, `PavementApp.kt`, `MainActivity.kt`, `Av2DashboardPanels.kt`, `EvaluationAndAmdahlTest.kt`, `Av2FullEvidenceTest.kt` e campanha de campo de 160,42 km (`concerns/logs_campo/` e Figuras 6–13).
* **Registro de Decisões e Commits:** Documentado em `docs/DECISIONS.md` (`D-01` a `D-13`) e `docs/THREAT_MODEL.md`, com 100% dos commits atribuídos exclusivamente a `arthur.souza6@estudante.ufla.br`.

---

## 7. Limitações Conhecidas

1. **Abstenção por Limiar vs. Predição Conforme:** A ferramenta `declarar_evidencia_insuficiente` baseia-se em limiares de acurácia e margem Softmax, não oferecendo garantia estatística formal *distribution-free* de taxa de cobertura como a predição conforme de Angelopoulos & Bates (2021).
2. **Congelamento dos Pesos do MLP:** Apenas a tabela de trechos ($N \le 64$), a matriz de transição $6\times 6$ e a reta NLMS se atualizam *online* no veículo; os pesos do MLP permanecem congelados após o treino nos 9 logs.
3. **Rótulo de Campo nos Logs da AV1:** Os 2 logs retidos congelados da AV1 precedem o botão estilo Waze (`manual_label`), usando referência física independente multi-amostra na avaliação cega; novas coletas com o botão já gravam o rótulo humano diretamente na 8ª coluna do CSV.
4. **Cifra de Transporte Intra-Frota:** Os pacotes UDP em LAN ad-hoc (`FleetWifiTransport`) não possuem DTLS/HMAC por sessão em redes Wi-Fi abertas, dependendo do isolamento do ponto de acesso dedicado da equipe (`docs/THREAT_MODEL.md`).
5. **Medição Energética Indireta:** A proteção de energia foi validada pelo recuo da bateria ($\le 15\%$) e temperatura via `BatteryManager`, sem uso de analisador externo de corrente contínua para medir Joules exatos por ciclo.

---

## 8. Declaração de Uso de Inteligência Artificial

* **Ferramentas Utilizadas:** Assistente de engenharia de software **Google Antigravity** (apoio à geração de código Kotlin/Compose, scripts Python de plotagem e formatação editorial).
* **Partes Assistidas:** Estruturação do `Av2DashboardPanels.kt` em Jetpack Compose, rascunho dos testes instrumentados/unitários, treinamento offline em Python do MLP 8×8×4 sobre os 9 logs de treino e formatação HTML/CSS deste relatório.
* **Verificação Realizada pelo Discente:** O autor revisou, depurou e validou manualmente toda a formulação matemática do RTA (Joseph & Pandya), a correção de colisão de IDs na frota multi-nó (`FleetCoordinator`), a política LFU-LRU, o ajuste de aquecimento e carga determinística do `AmdahlBenchmark`, a execução integral de `./gradlew testDebugUnitTest assembleDebug` e a consistência entre `av2_evidence.json` e todas as tabelas/gráficos apresentados.

---

## 9. Leitura em Camadas (Anexo G — Figura 13 e Figura 14)

A análise de comoditização em sete camadas proposta por de Miranda Neto (2026b) permite auditar exatamente onde o nó de pavimento conquistou soberania e onde permanece dependente (Figura 13 e Figura 14):

![Figura 13 e 14: Leitura nas Sete Camadas e Cascata de Resolução sem Nuvem](docs/figuras/av2_fig13_leitura_camadas.png)
*Figura 13 (esquerda) e Figura 14 (direita): Posicionamento efetivo do sistema nas sete camadas de comoditização e cascata de resolução com o degrau de internet deliberadamente removido.*

| Camada (Miranda Neto, 2026b) | Posição Efetiva do Sistema | Justificativa / Onde Fica Aquém do Anexo G |
| :--- | :---: | :--- |
| **L1 — Silício & Energia** | Dependente / Concedida | Executa sobre SoC Qualcomm Snapdragon 8 Gen 2, MEMS e receptor GNSS do Galaxy Tab S9. |
| **L2 — Gênese do Modelo** | Dependente / Concedida | Pesos do MLP e arquitetura definidos em desenvolvimento; sem soberania de treino de fronteira. |
| **L3 — Inferência & Decisão** | **Tomada por Inteiro** | Cache Semântico, MLP offline, `OutputValidator` e recuo para `RuleEngine` rodam 100% na borda. |
| **L4 — Adaptação & Memória** | **Tomada Parcialmente** | `OnlinePavementLearner` O(1) + Markov + NLMS + Waze Ground Truth; pesos MLP ainda congelados. |
| **L5 — Protocolo & Rede Aberta** | Parcial (LAN local) | Frota Wi-Fi UDP (`FleetWifiTransport`) sobre hotspot; sem DHT/libp2p ou consenso bizantino (Apêndice A). |
| **L6 — Confiança Institucional** | Substrato Técnico | `AndroidKeyStore` + AES-GCM + zero nuvem (LGPD); confiança institucional exige década de operação. |
| **L7 — Mercado & Aplicação** | Dependente / Externa | Adoção depende de integração com secretarias municipais de obras e concessionárias rodoviárias. |

* **Onde o sistema tomou controle:** Conquistou-se **soberania integral na Camada 3 (Inferência e Decisão)** e **soberania parcial na Camada 4 (Adaptação e Memória Local)**. O dispositivo adquire, reconcilia, aprende os trechos críticos de Lavras ($O(1)$), decide com `LocalModelEngine`, valida JSON e recua deterministicamente para `RuleEngine` sem enviar um único byte para nuvens externas. Na **Camada 5**, implementou-se transporte P2P local via UDP Wi-Fi (`FleetWifiTransport`), porém restrito a ponto de acesso da equipe (longe de uma malha `libp2p`/DHT descrita no Apêndice A do paper). Na **Camada 6**, existe apenas **substrato técnico** (AES-256-GCM no Keystore e conformidade LGPD), sem confiança institucional acumulada, que exige anos de auditoria pública.
* **Onde permanece dependente:** As **Camadas 1 (Silício/Hardware)** e **2 (Gênese do Modelo)** permanecem concedidas: o nó depende do SoC Qualcomm Snapdragon, sensores MEMS/GNSS da Samsung e de arquitetura/pesos definidos em fase de desenvolvimento. A **Camada 7** depende de adoção institucional por prefeituras e concessionárias.
* **Cascata com degrau de internet removido (Figura 14):** Diferentemente de sistemas de conhecimento aberto, o dado processado aqui é rastro geográfico contínuo de um cidadão identificável; portanto, quando o cache e o modelo local falham ou têm baixa confiança, **não se consulta a nuvem** — o sistema recua para regras físicas determinísticas ou abstém-se via `declarar_evidencia_insuficiente`.
* **Contraditório e Limite da Tese (Anexo G.7):** Em contraste à tese descentralizada de Miranda Neto (2026b), análises de escala como **Epoch AI (2025)** mostram que treinamentos descentralizados operam ~1.000× abaixo da fronteira em poder computacional, e o cenário **AI 2027 (Kokotajlo et al., 2025)** projeta aceleração concentradora de capacidades. Aplicado ao nosso domínio, discorda-se de qualquer leitura que sugira que nós móveis locais substituirão modelos fundacionais ou dispensarão infraestrutura centralizada de engenharia viária: embora um nó de borda tome a Camada 3 com excelência para detecção imediata de buracos, a **calibração multi-veículo em larga escala e a validação por visão computacional de fronteira** continuam sofrendo a **parede de memória e capital** das Camadas 1 e 2. Além disso, como o próprio Anexo G reconhece, nossa abstenção por limiar não entrega ainda a garantia formal de cobertura da predição conforme.

---

## Referências
* de MIRANDA NETO, A. *Central Brains and the Decentralization Frontier: Institutional Sovereignty Through a Decentralized Protocol — A Seven-Layer Commoditization Analysis of Large Language Model Systems*. UFLA, 2026b.
* KOKOTAJLO, D. et al. *AI 2027*. AI Futures Project, 2025.
* EPOCH AI. *How Far Can Decentralized Training Over the Internet Scale?* Gradient Updates, 2025.
* BANG, F. *GPTCache: An Open-Source Semantic Cache for Large Language Model Applications*. ACL NLP-OSS, 2023.
* ANGELOPOULOS, A. N.; BATES, S. *A Gentle Introduction to Conformal Prediction and Distribution-Free Uncertainty Quantification*. arXiv:2107.07511, 2021.
