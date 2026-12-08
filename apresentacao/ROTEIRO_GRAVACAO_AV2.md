# Roteiro de Gravação — Apresentação Final (AV2)
**Projeto:** Fragmented Learning — Nó Ciberfísico de Borda para Qualidade de Pavimento  
**Disciplina:** GAT108 — Automação Avançada (2026/2) — UFLA  
**Apresentador:** Arthur Amaral Públio de Souza  
**Slides:** [apresentacao_av2.html](apresentacao_av2.html) *(11 slides — dentro do teto da Seção 11.3)*  
**Duração Alvo:** **20 min 30 s** *(folga segura dentro do corte rígido de 22 min)*

---

## Checklist Antes de Apertar REC (5 minutos antes)

1. **Slides prontos:** abra `apresentacao/apresentacao_av2.html` no navegador em tela cheia (`F11`) e teste as setas `←` / `→`.
2. **Tablet espelhado no PC:** conecte o **Samsung Galaxy Tab S9 FE** via USB e abra o espelhamento no **Android Device Hub** (ou *Running Devices* do Android Studio) ao lado ou em outra janela pronta para alternar com `Alt+Tab`.
3. **Rede Wi-Fi para a Frota:** conecte **PC e tablet no mesmo Wi-Fi** (ou no Hotspot do celular). Confirme o IP do tablet na aba **Frota** do app (ex.: `192.168.1.107`).
4. **Terminal já engatilhado:** deixe um terminal aberto na pasta do projeto com o comando abaixo digitado (sem apertar Enter ainda, ou já rodando com o tablet desligado da frota):
   ```bash
   python3 concerns/fleet_peer_node.py --node-id Notebook-No2 --skew-ms 12420 --peer-ip <IP_DO_TABLET>
   ```
5. **App no estado inicial limpo:** abra o app no tablet na aba **Operação**, confirme que o Switch do modelo local está **LIGADO**, e deixe o volume/microfone testados com cronômetro visível.

---

## Mapa de Tempos (3 Blocos Obrigatórios)

| Bloco | Slides | Janela de Tempo | Duração |
| :--- | :---: | :---: | :---: |
| **Bloco 1 — Fundamentação (Como e Por quê)** | Slides 1 a 6 | `00:00 – 07:45` | 7 min 45 s |
| **Bloco 2 — MVP ao Vivo no Tablet** | Slide 7 + Espelhamento | `07:45 – 16:30` | 8 min 45 s |
| **Bloco 3 — Resultados Quantitativos e Crítica** | Slides 8 a 11 | `16:30 – 20:30` | 4 min 00 s |

> **Dica de ouro para nota Excelente:** fale como se estivesse explicando suas decisões de engenharia para outro engenheiro — **não leia o slide palavra por palavra**. Use o slide como apoio visual e sempre conecte **como funciona → por que escolheu assim → o que descartou**.

---

## BLOCO 1 — FUNDAMENTAÇÃO (`00:00 – 07:45`)

### Slide 1 — Capa (`00:00 – 00:35` | 35 s)
- **Na tela:** Slide 1 (Capa + 4 KPIs).
- **Fala sugerida:**
  > "Olá, meu nome é Arthur Públio e vou apresentar a entrega final da AV2 de Automação Avançada: o **Fragmented Learning**, um nó ciberfísico de borda rodando 100% offline no Samsung Galaxy Tab S9 para monitorar a qualidade do pavimento.  
  > Na AV1 o sistema apenas sentia, reconciliava e detectava impactos. Agora na AV2 ele fecha o ciclo completo: garante prazos de tempo real, aprende online em memória constante, decide com um agente substituível, cifra dados sensíveis no Keystore e coopera em frota via Wi-Fi local — tudo validado com mais de **715 mil amostras reais**, incluindo uma campanha nova de **160 km contínuos** feita ontem."

---

### Slide 2 — Por que 3 Camadas na Borda? (`00:35 – 02:00` | 1 min 25 s)
- **Na tela:** Aponte com o mouse para os 3 cards (Camada 1 → 2 → 3) e depois para a faixa vermelha de alternativas descartadas.
- **Fala sugerida:**
  > "Antes de entrar nos algoritmos, o primeiro **porquê** do projeto é arquitetural: por que dividir em três camadas e tirar completamente a nuvem?  
  > Porque cada tarefa tem um prazo e um risco diferente.  
  > Na **Camada 1**, de tempo real, lemos acelerômetro e GPS Doppler a 20 a 50 Hz, gravamos num buffer circular `O(1)` e aplicamos a reconciliação física `a_z - 0,5v = 0` com teste Qui-Quadrado — isso precisa rodar em menos de 1 milissegundo sem travar.  
  > Na **Camada 2**, em janelas de 1 segundo, entra o aprendizado online, porque a física pura não distingue bem uma rodovia rápida de um buraco urbano — o sistema precisa aprender o perfil da via.  
  > E na **Camada 3**, o agente de decisão, o cofre cifrado e a frota Wi-Fi operam fora do caminho crítico do sensor.  
  > **O que descartamos de propósito:** primeiro, mandar telemetria bruta para a nuvem — além de depender de 4G na estrada, coordenada GPS é dado pessoal sensível pela LGPD. Segundo, processar tudo na thread da interface — qualquer pausa de tela perderia amostras. E, para ter verdade de campo real, incluímos um botão estilo **Waze** com *lookback* de 2 segundos que captura o pico mecânico logo antes da reação humana."

---

### Slide 3 — Tempo Real e Malha Térmica (`02:00 – 03:25` | 1 min 25 s)
- **Na tela:** Mostre o card de RTA e depois o gráfico da malha térmica (`av2_fig6`).
- **Fala sugerida:**
  > "Na Capacidade 6, a pergunta era: **como provar que o sistema não estoura prazos e não frita o tablet no painel do carro?**  
  > Em vez de chutar tempo de execução ou olhar só a média, instrumentamos as 7 tarefas do app com o algoritmo de **Welford em O(1)** para medir média, desvio padrão e **P99**, e rodamos **Análise de Tempo de Resposta (RTA)** exata por prioridades fixas.  
  > Mesmo usando o pior caso medido (`C_i` máximo), a utilização total ficou em **1,83%** — muito abaixo do limite de Liu e Layland de 72,8% — e a tarefa mais lenta fecha em **5,52 ms**, com mais de **39 ms de folga** na camada crítica.  
  > E por que a **malha térmica** com histerese? Porque no para-brisa do carro a bateria esquenta e o Android mata processos pesados. Lendo a temperatura a 1 Hz, o controlador derruba a frequência em degraus — 20, 10, 5 até 2 Hz — e pausa o modelo neural nos estados *HOT* e *CRITICAL*. A histerese evita que o sistema fique oscilando no limiar. Na prática, na viagem de 160 km, o tablet sustentou **49 Hz por duas horas seguidas** sem falhas."

---

### Slide 4 — Aprendizado Online O(1) (`03:25 – 04:50` | 1 min 25 s)
- **Na tela:** Aponte os 3 blocos internos, o card vermelho de descartados e o gráfico (`av2_fig7`).
- **Fala sugerida:**
  > "Na Capacidade 7, precisávamos aprender padrões recorrentes **sem deixar a memória crescer ao longo do tempo**.  
  > **Como funciona:** a cada janela de 1 segundo, o `OnlinePavementLearner` atualiza três estruturas fixas: uma reta adaptativa **NLMS** que aprende a vibração normal do carro fora de impactos; uma **cadeia de Markov 6×6** que classifica o regime da via e prevê o próximo estado; e um mapa de no máximo **64 trechos** de 150 metros atualizado por Welford.  
  > Aqui duas alternativas foram descartadas com base em evidência real: primeiro, **treino em lote ou k-means**, que exigiria guardar histórico crescente em RAM. Segundo, **evicção LRU pura** na tabela de 64 locais — quando rodamos nos nossos logs reais, 7 viagens longas de rodovia expulsavam todos os trechos urbanos de Lavras da memória! Por isso trocamos para **LFU-LRU**, que protege locais revisitados com frequência.  
  > Congelando a separação em 3 de novembro e testando nos dados retidos — e até 35 dias depois na viagem nova de 160 km — a predição fora da amostra passou de **81% para 83,8% Top-1**, reconhecendo **49 dos 64 trechos** sem jamais passar do limite O(1)."

---

### Slide 5 — Agente Substituível (`04:50 – 06:15` | 1 min 25 s)
- **Na tela:** Aponte as 4 garantias à esquerda e o log de 6 cenários de fallback à direita.
- **Fala sugerida:**
  > "Na Capacidade 8 — que é critério eliminatório — o princípio central é: **o agente é código determinístico (`PavementAgent`); o modelo de IA é uma peça trocável, não o chefe do sistema**.  
  > **Como garantimos isso:** o modelo neural (uma MLP leve 8×8×4 acelerada por um **Cache Semântico O(1)**) fica atrás da interface `DecisionEngine`, isolado em uma thread com orçamento estrito de **25 ms**. A saída precisa passar pelo `OutputValidator` em JSON estrito dentro de um catálogo fechado de 4 ferramentas.  
  > Se o sensor estiver degradado, o modelo **se abstém** chamando `declarar_evidencia_insuficiente` em vez de chutar um buraco. E se o modelo devolver JSON corrompido, inventar ferramenta, estourar timeout, entrar em alerta térmico ou for **removido em tempo de execução**, o `RuleEngine` assume na hora com **zero exceções**.  
  > **O que descartamos:** colocar um LLM GGUF dentro da malha de 50 ms — o custo térmico e a latência de centenas de milissegundos destruiriam o determinismo da Camada 1."

---

### Slide 6 — Segurança (AES-GCM) & Frota Offline (`06:15 – 07:45` | 1 min 30 s)
- **Na tela:** Aponte Cofre AES-GCM → Frota UDP/SNTP → Gráfico de fusão (`av2_fig9`).
- **Fala sugerida:**
  > "Na Capacidade 9 temos dois pilares: **privacidade em repouso** e **cooperação em frota sem servidor**.  
  > No **cofre local**, por que não cifrar tudo cegamente nem salvar chave em `SharedPreferences`? Porque coordenadas GPS e notas identificam a rotina do motorista (LGPD), enquanto severidade e χ² são métricas físicas anônimas úteis para consulta rápida. Então geramos uma chave **AES-256** dentro do hardware do **Android Keystore**, deixamos metadados operacionais consultáveis e ciframos `lat`, `lon`, `nota` e `motor` individualmente com **AES-256-GCM**, **IV aleatório de 12 bytes por linha** e tag de integridade — além de `allowBackup="false"`.  
  > Na **frota offline**, dois carros na rua não têm relógios sincronizados — uma deriva de 12 segundos faria o mesmo buraco parecer dois eventos diferentes. Por isso usamos **UDP na porta 45678** sobre o Wi-Fi/Hotspot local com **SNTP de 4 timestamps** (escolhendo o menor RTT) para medir a deriva θ, alinhar os timestamps e fundir as detecções num único alerta ponderado pela variância do GPS.  
  > E deixo explícita uma **limitação documentada no nosso `THREAT_MODEL.md` (Ameaça A6)**: a criptografia AES-GCM protege o banco em repouso, enquanto os pacotes UDP intra-frota trafegam em claro na LAN dedicada da equipe — adicionar DTLS/HMAC entre pares é o próximo passo para TRL 7."

---

## BLOCO 2 — DEMONSTRAÇÃO AO VIVO NO TABLET (`07:45 – 16:30` | 8 min 45 s)

> **Transição:** passe para o **Slide 7** por 10 segundos (para quem assiste ver o mapa da demo) e então mude a janela / foco para o **tablet espelhado ao vivo** (Android Device Hub) + terminal no momento da Frota.

### Demo 1 — Operação, Waze, Agente & Desligar Modelo (`07:45 – 10:15` | 2 min 30 s)
- **Ações no tablet (Aba `Operação`):**
  1. Toque em **LIGAR** (mostre acelerômetro e GPS ativos no topo).
  2. Toque em **⚠️ REPORTAR BURACO AGORA** (mostre o banner estilo Waze com pico `az` e botão `DESFAZER`).
  3. Role até o card **🤖 Agente Substituível (Cap. 8)**:
     - Toque em **Buraco Teste** → aponte para o **JSON da chamada** visível no terminal escuro do card (`emitir_alerta_buraco`, motor `LocalModelEngine`, latência em ms).
     - Toque em **Abstenção** → mostre a ferramenta `declarar_evidencia_insuficiente` sendo escolhida sob sensor degradado.
     - Toque em **JSON Inválido** e depois em **Timeout** → mostre a tag **FALLBACK** e o motivo de recuo para `RuleEngine`.
     - **MOMENTO ELIMINATÓRIO:** **DESLIGUE o Switch** do modelo local (topo do card) → toque novamente em **Buraco Teste** → mostre que o app **não trava e segue emitindo alerta normalmente via `RuleEngine`**. Depois pode religar o Switch.
- **Fala sugerida:**
  > "Vou mostrar agora o aplicativo rodando ao vivo no Galaxy Tab S9. Primeiro ligo a aquisição e aciono o botão estilo Waze — ele olha 2 segundos para trás no buffer circular e marca o impacto.  
  > Aqui no card do Agente, ao disparar um buraco de teste, vemos o **JSON exato da ferramenta** validado na tela. Em *Abstenção*, com sensor ruim, ele recusa chutar e retorna `declarar_evidencia_insuficiente`. Agora vou provocar falhas de propósito: injeto **JSON Inválido** e **Timeout** — nos dois casos o validador intercepta e cai para o `RuleEngine` sem crash.  
  > E agora o teste eliminatório: **desligo o modelo neural em execução**. Disparo novo evento e o sistema continua operando perfeitamente pelo `RuleEngine`."

---

### Demo 2 — Eventos & Criptografia AES-256-GCM (`10:15 – 11:30` | 1 min 15 s)
- **Ações no tablet (Aba `Eventos`):**
  1. Toque em **Gravar Evento Cifrado** 2 vezes (ou mostre os registros já gravados da viagem).
  2. Mostre na visão escura (**Cifrado no SQLite**) que o **IV de 12 bytes muda em cada registro** e que o payload está em hexadecimal ilegível.
  3. Toque em **Decifrar c/ Keystore** → mostre os cards verdes com latitude, longitude e nota decifrados em memória.
- **Fala sugerida:**
  > "Na aba **Eventos**, vemos a chave ativa no `AndroidKeyStore`. Ao gravar dois eventos seguidos, repare que o **IV de 12 bytes é completamente diferente** em cada linha e as coordenadas ficam num blob hexadecimal ilegível em disco. Quando clico em **Decifrar c/ Keystore**, o cofre autentica a tag GCM e revela latitude, longitude e notas somente em memória."

---

### Demo 3 — Aprendizado Online O(1) (`11:30 – 12:45` | 1 min 15 s)
- **Ações no tablet (Aba `Aprendizado`):**
  1. Toque em **Rodar Aprendizado & Validação Fora da Amostra** (aguarde ~2–3 s concluir).
  2. Aponte para o bloco azul de **Resultado em Dados Retidos** (Acurácia Top-1, MAE, `O(1): true`) e role brevemente pela lista de **Trechos Recorrentes Descobertos (`X/64`)**.
- **Fala sugerida:**
  > "Na aba **Aprendizado**, rodo a validação fora da amostra direto no tablet. Ele treina em fluxo contínuo, congela o modelo e avalia nas janelas retidas — mostrando a previsão do próximo estado, a acurácia Top-1, o MAE e a lista de trechos descobertos respeitando estritamente o teto O(1) de 64 trechos."

---

### Demo 4 — Malha Térmica, RTA e Benchmarks (`12:45 – 14:30` | 1 min 45 s)
- **Ações no tablet (Aba `Desempenho`):**
  1. No card **🌡️ Malha Térmica**, clique em sequência: **32°C** (`20 Hz`, MLP Permitido) → **43°C** (`5 Hz`, MLP Pausado) → **46°C** (`2 Hz`, Crítico) → **Real** (volta ao sensor real da bateria).
  2. Aponte para a tabela **⏱️ Escalonabilidade RTA** (Utilização `U%`, `P99`, `R_i`, **ESCALONÁVEL ✅**).
  3. Mostre o card **📊 Ensaio Cego + Lei de Amdahl** (já populado pelo passo anterior ou clique em **Executar Ensaio Cego + Amdahl (5×)** se estiver vazio).
- **Fala sugerida:**
  > "Na aba **Desempenho**, vou injetar aquecimento na malha térmica: em 32°C estamos a 20 Hz com MLP ligado; subindo para 43°C ele recua para 5 Hz e pausa o modelo neural; em 46°C cai para 2 Hz em modo crítico; voltando para *Real*, retorna à leitura da bateria.  
  > Logo abaixo temos o RTA calculado ao vivo com utilização abaixo de 2%, e os resultados do **Ensaio Cego** e da **Lei de Amdahl (5 repetições)** executados no próprio hardware."

---

### Demo 5 — Frota Multi-Nó ao Vivo: PC ↔ Tablet (`14:30 – 16:30` | 2 min 00 s)
- **Ações no tablet (Aba `Frota`) + Terminal do PC:**
  1. No tablet, abra a aba **Frota** e toque em **Ligar Frota UDP** (mostre o IP Wi-Fi local, ex.: `192.168.1.107`, e status `Frota ativa na porta UDP 45678`).
  2. No terminal do PC (visível ao lado na gravação), execute:
     ```bash
     python3 concerns/fleet_peer_node.py --node-id Notebook-No2 --skew-ms 12420 --peer-ip 192.168.1.107
     ```
  3. Espere ~2 segundos: mostre no terminal `SYNC_RESP enviado` e no tablet o card **Pares Descobertos** listando `Notebook-No2` com **`Deriva θ ≈ 12420 ms`** e `RTT`.
  4. Aperte **`Enter`** no terminal do PC (envia um buraco com relógio adiantado em +12,4 s) e, em até **6 segundos**, clique em **Enviar Buraco** no tablet.
  5. Aponte nos dois lados:
     - No terminal do PC: `OBS recebida de TabS9-SM-X510`.
     - No tablet (*Alertas Fundidos Multi-Nó*): card verde corroborado por **2 nós**, mostrando **Spread Bruto (~12 s) → Corrigido (< 6 s)**.
  6. *(Opcional — ou Plano B se a rede da sala falhar):* clique em **Demo 3 Nós Local** para mostrar também o cenário determinístico com 3 veículos (`+12,4 s` e `-8,6 s`).
- **Fala sugerida:**
  > "Por fim, na aba **Frota**, ligo o transporte UDP 45678 no tablet e subo aqui no notebook o segundo nó com uma deriva artificial de **+12,4 segundos**.  
  > Em dois segundos eles se descobrem na LAN, trocam os 4 timestamps SNTP e o tablet já mede a deriva de cerca de 12.420 ms.  
  > Agora aperto Enter no PC para enviar um buraco com esse relógio adiantado e envio o mesmo buraco aqui no tablet: o PC recebe o evento do tablet, e o tablet corrige os 12 segundos de deriva e **funde os dois em um único alerta verde corroborado por 2 nós**."

---

## BLOCO 3 — RESULTADOS QUANTITATIVOS & CRÍTICA (`16:30 – 20:30` | 4 min 00 s)

> **Transição:** volte para o navegador dos slides no **Slide 8**.

### Slide 8 — Ensaio Cego Oficial (`16:30 – 17:30` | 1 min 00 s)
- **Fala sugerida:**
  > "Indo aos números com condição de medição declarada: no ensaio cego sobre **100.643 amostras retidas** (3.194 janelas de 500 ms, congeladas em 3 de novembro, seed 2026), respondemos à pergunta central: **o modelo agregou valor?**  
  > Sim. O `RuleEngine` já tinha 100% de Recall, mas gerava 120 falsos positivos (F1 de 62,3%). A MLP reduziu os falsos positivos em **75%** (para 29) mantendo **100% de Recall**, levando o **F1 para 87,2%**. E com o **Cache Semântico**, a latência caiu 44% — ficando até ligeiramente mais rápida que as regras (36,5 µs).  
  > **Limitação honesta:** a precisão ainda estaciona em 77% porque lombadas e remendos fortes produzem assinatura parecida usando só aceleração no eixo Z."

---

### Slide 9 — Campanha Real de 160,42 km (`17:30 – 18:45` | 1 min 15 s)
- **Fala sugerida:**
  > "Para provar generalização real, rodamos ontem uma campanha contínua de **160,42 km** (2 horas, 356 mil amostras a 49 Hz) de Divinópolis a Lavras, **sem retreinar** o modelo congelado há 35 dias.  
  > Olhando o gráfico da direita, fica claríssimo **por que precisamos das 3 camadas na estrada**: entre 90 e 119 km/h, a Camada 1 pura (MQP) gera **90,4% de falsos positivos** (F1 de 1,5%). O `RuleEngine` já derruba quase tudo para F1 de 49,4%, e a **MLP congelada chega a F1 de 80,1% com 100% de Recall** nos 113 choques reais.  
  > O aprendizado O(1) atingiu **83,75% Top-1** e reconheceu **49 dos 64 trechos** ao chegar em Lavras; 119 alertas foram cifrados com 119 IVs únicos; e em **4 das 5 marcações do botão Waze**, o agente já tinha detectado o impacto **2 a 4,6 segundos antes** do toque humano."

---

### Slide 10 — Lei de Amdahl & TRL 6 (`18:45 – 19:35` | 50 s)
- **Fala sugerida:**
  > "No experimento da **Lei de Amdahl** (5 repetições, 1.200 amostras em 4 núcleos), estimamos fração paralelizável de **71,6% sem cache** e **66,2% com cache**. Por que o *p* cai com cache? Porque o cache reduz o tempo absoluto de 1 thread em 12,7%, encolhendo a parte paralela enquanto o custo serial de sincronização permanece — comportamento previsto exatamente pela teoria.  
  > Quanto à maturidade, nos classificamos em **TRL 6** — protótipo completo validado em ambiente relevante por 160 km. Não declaramos TRL 7 porque ainda falta campanha multi-semana em frota municipal e autenticação DTLS/HMAC no canal UDP."

---

### Slide 11 — Leitura em 7 Camadas e Fechamento (`19:35 – 20:30` | 55 s)
- **Fala sugerida:**
  > "Para fechar com uma leitura crítica em 7 camadas: **conquistamos autonomia real nas camadas L3 e parte de L4** — inferência, aprendizado O(1), fallback e cofre rodaram 160 km sem enviar 1 byte para a nuvem, removendo o degrau de internet da arquitetura.  
  > Mas reconhecemos sem ilusão onde **continuamos dependentes**: no silício (L1), no sistema/Keystore (L2) e na adoção institucional (L7).  
  > E nossa posição crítica frente ao debate de escala: para sinais tabulares e MEMS a 50 Hz, a borda resolve hoje com menos de 2% de CPU; mas se evoluirmos para visão computacional pesada de asfalto, a parede de memória e o ritmo de escala dos modelos de fronteira ainda impõem limites claros à descentralização pura.  
  > Deixamos de fora de propósito um detalhamento de código linha a linha para priorizar as decisões de arquitetura e a demonstração real. Obrigado, estou à disposição para a arguição."

---

## Cola Rápida para Arguição (8 min) — Perguntas Mais Prováveis

| Pergunta da Banca | Resposta Direta (15–20 s) |
| :--- | :--- |
| **"Por que os pacotes UDP da frota não são cifrados?"** | *"Ciframos em repouso no SQLite com AES-256-GCM + Keystore porque ali ficam as rotas históricas (PII). Na rede local, assumimos Wi-Fi/Hotspot dedicado da equipe (WPA2/WPA3) e declaramos explicitamente a ausência de DTLS/HMAC no UDP como risco residual **A6** no `THREAT_MODEL.md`, planejado para TRL 7."* |
| **"Por que trocou LRU por LFU-LRU na Cap. 7?"** | *"Porque nos logs reais de 359 mil amostras, 7 trajetos rodoviários enchiam a tabela de 64 locais e expulsavam os trechos urbanos de Lavras. Com LFU-LRU, locais revisitados acumulam visitas e sobrevivem na memória O(1)."* |
| **"Por que não usou um LLM local no agente?"** | *"Pelo orçamento temporal e térmico: nossa Camada 1 roda a 20–50 Hz (período de 20–50 ms). Um LLM GGUF levaria centenas de milissegundos e aqueceria o tablet, enquanto a MLP 8×8×4 + Cache Semântico decide em 36,5 µs com contrato JSON estrito."* |
| **"Por que o MQP puro teve 90% de falso positivo na rodovia?"** | *"Porque o modelo linear `a_z - 0,5v = 0` assume que a vibração escala linearmente com a velocidade; a 100 km/h em asfalto bom, a vibração real é menor que `0,5v`, gerando resíduo alto. É exatamente isso que justifica a Camada 2 (reta NLMS) e a Camada 3 (MLP)."* |
| **"Como o tablet descobre o notebook sem servidor?"** | *"Ambos dão `bind` na porta UDP `45678` e mandam pacotes `HELLO` em broadcast na LAN a cada 2 s. Quando o kernel entrega o pacote ao socket, o cabeçalho UDP já traz o IP de origem do par, dispensando servidor central — e ainda temos entrada manual de IP caso o roteador filtre broadcast."* |
| **"Por que você disse que está em TRL 6 e não TRL 7?"** | *"TRL 6 exige demonstração em ambiente relevante — cumprimos com 160,4 km reais no carro. TRL 7 exige operação continuada em ambiente operacional real (frota municipal multi-semana) e endurecimento de segurança de rede (DTLS/HMAC no UDP)."* |
