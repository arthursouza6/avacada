package com.example.pavementquality.domain.learning

/**
 * Separação oficial e congelada dos dados reais de campo coletados no Galaxy Tab S9.
 *
 * Atende às Capacidades 7 e 10 (evidência de data de congelamento e prevenção de data leakage):
 * - 9 logs de treino/ajuste online (2 urbanos em Lavras + 7 rodoviários)
 * - 2 logs retidos congelados para validação fora da amostra e ensaio cego (1 urbano + 1 rodoviário/chegada)
 */
object DatasetSplit {
    const val FREEZE_DATE: String = "2026-11-03"
    const val SPLIT_POLICY: String =
        "Separação estratificada (urbano + rodoviário) congelada após a coleta da AV1; logs retidos nunca são usados no ajuste de parâmetros."

    val TRAINING_LOGS: List<String> = listOf(
        "pavement_log_20261024_121748.csv", // Urbano Lavras (20.799 amostras)
        "pavement_log_20261024_125006.csv", // Urbano Lavras (26.787 amostras)
        "pavement_log_20261030_174730.csv", // Rodoviário (17.320 amostras)
        "pavement_log_20261030_184817.csv", // Rodoviário (3.599 amostras)
        "pavement_log_20261030_185457.csv", // Rodoviário (3.139 amostras)
        "pavement_log_20261030_185801.csv", // Rodoviário (57.032 amostras)
        "pavement_log_20261030_190737.csv", // Rodoviário (36.658 amostras)
        "pavement_log_20261030_191408.csv", // Rodoviário (25.556 amostras)
        "pavement_log_20261030_191832.csv"  // Rodoviário (67.552 amostras)
    )

    val HELD_OUT_BLIND_LOGS: List<String> = listOf(
        "pavement_log_20261024_165517.csv", // Urbano Lavras retido (58.673 amostras)
        "pavement_log_20261030_192954.csv"  // Rodoviário/chegada urbana retido (41.970 amostras)
    )
}
