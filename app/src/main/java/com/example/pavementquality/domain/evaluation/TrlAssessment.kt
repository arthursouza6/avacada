package com.example.pavementquality.domain.evaluation

data class TrlLevelJustification(
    val level: Int,
    val title: String,
    val status: String,
    val evidenceInProject: String
)

/**
 * Capacidade 10 — Avaliação de Maturidade Tecnológica (TRL 1 a 9) justificada nível a nível.
 */
object TrlAssessment {
    const val CURRENT_TRL = 6

    fun evaluateAllLevels(): List<TrlLevelJustification> = listOf(
        TrlLevelJustification(
            level = 1,
            title = "Princípios básicos observados e formulados",
            status = "ATINGIDO",
            evidenceInProject = "Modelagem da resposta vertical de suspensão sob velocidade horizontal (a_z - k·v = 0), propagação de covariância de sensores e tese de soberania operacional em borda."
        ),
        TrlLevelJustification(
            level = 2,
            title = "Conceito tecnológico e aplicação formulados",
            status = "ATINGIDO",
            evidenceInProject = "Proposta formal (PROPOSAL.md) definindo arquitetura em 3 camadas (Tempo Real 20Hz, Aprendizado O(1) e Agente Substituível) para monitoramento asfáltico offline."
        ),
        TrlLevelJustification(
            level = 3,
            title = "Prova de conceito analítica e experimental",
            status = "ATINGIDO",
            evidenceInProject = "Suíte determinística de testes unitários (ModelsTest, ReconcilerTest, FaultInjectionTest) provando invariantes fail-fast, teste Qui-Quadrado e detecção de falhas com semente fixa."
        ),
        TrlLevelJustification(
            level = 4,
            title = "Validação de componentes em ambiente de laboratório",
            status = "ATINGIDO",
            evidenceInProject = "Validação isolada e integrada na JVM de todos os módulos: TrackRecord (10x estresse concorrente), TaskProfiler/RTA, OnlinePavementLearner O(1), PavementAgent, AesGcmVault e FleetCoordinator."
        ),
        TrlLevelJustification(
            level = 5,
            title = "Validação em ambiente relevante (dados reais e rede local)",
            status = "ATINGIDO",
            evidenceInProject = "Ensaios com 359.084 amostras reais de campo (11 trajetos urbanos e rodoviários), validação fora da amostra nos 2 logs retidos congelados, ensaio cego e troca UDP multi-nó."
        ),
        TrlLevelJustification(
            level = 6,
            title = "Protótipo demonstrado em ambiente relevante",
            status = "ATINGIDO (NÍVEL ATUAL)",
            evidenceInProject = "Aplicativo Android completo embarcado no Samsung Galaxy Tab S9 rodando Foreground Service contínuo (>26 min com tela bloqueada), cifra AES-256-GCM no Keystore, marcação Waze, malha térmica e cooperação multi-nó em ponto de acesso Wi-Fi."
        ),
        TrlLevelJustification(
            level = 7,
            title = "Demonstração do protótipo em ambiente operacional contínuo",
            status = "NÃO ATINGIDO (PRÓXIMO PASSO)",
            evidenceInProject = "Exige campanha prolongada em frotas municipais reais (semanas de operação contínua com múltiplos veículos rodando simultaneamente em vias públicas e correlação com inspeção visual da prefeitura)."
        ),
        TrlLevelJustification(
            level = 8,
            title = "Sistema completo, qualificado e homologado",
            status = "NÃO ATINGIDO",
            evidenceInProject = "Exige qualificação de hardware embarcado (suporte antivibração padronizado), certificação de calibração por classe de veículo, testes de compatibilidade térmica estendida e auditoria formal de segurança."
        ),
        TrlLevelJustification(
            level = 9,
            title = "Sistema comprovado em missão operacional plena",
            status = "NÃO ATINGIDO",
            evidenceInProject = "Exige implantação rotineira em frota pública ou concessionária rodoviária com manutenção integrada aos ciclos de recapeamento e SLA de operação."
        )
    )

    fun toMarkdownTable(): String {
        val sb = StringBuilder()
        sb.appendLine("| Nível | Definição (NASA/ABNT) | Status no Projeto | Evidência Concreta / O que falta |")
        sb.appendLine("| :---: | :--- | :---: | :--- |")
        for (item in evaluateAllLevels()) {
            sb.appendLine("| **TRL ${item.level}** | ${item.title} | **${item.status}** | ${item.evidenceInProject} |")
        }
        return sb.toString()
    }
}
