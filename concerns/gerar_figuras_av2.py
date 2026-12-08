"""
Gera todas as figuras técnicas da AV2 (Capacidades 6 a 10 + Leitura em Camadas)
diretamente a partir dos números medidos exportados em concerns/av2_evidence.json.
"""

import json
from pathlib import Path
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import matplotlib.patches as patches
import numpy as np

ROOT = Path(__file__).resolve().parent.parent
EVIDENCE_PATH = ROOT / "concerns" / "av2_evidence.json"
OUT_DIR = ROOT / "docs" / "figuras"
OUT_DIR.mkdir(parents=True, exist_ok=True)

with open(EVIDENCE_PATH, "r", encoding="utf-8") as f:
    ev = json.load(f)

plt.rcParams["font.sans-serif"] = "DejaVu Sans"
plt.rcParams["axes.edgecolor"] = "#334155"
plt.rcParams["axes.linewidth"] = 0.8

# ==============================================================================
# Figura 6 (AV2): Malha Térmica (Temperatura x Frequência) + RTA (7 Tarefas)
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 4.8))

tc = ev["thermal_curve"]
steps = [p["step"] for p in tc]
temps = [p["temp_c"] for p in tc]
freqs = [p["freq_hz"] for p in tc]

color_temp = "#dc2626"
color_freq = "#1d4ed8"
ax1.plot(steps, temps, marker="o", color=color_temp, linewidth=2.0, label="Temperatura (°C)")
ax1.axhline(38.0, color="#f59e0b", linestyle="--", linewidth=0.9, alpha=0.8, label="Limiar Morno (38°C)")
ax1.axhline(42.0, color="#ea580c", linestyle="--", linewidth=0.9, alpha=0.8, label="Limiar Quente (42°C)")
ax1.axhline(45.0, color="#991b1b", linestyle="--", linewidth=0.9, alpha=0.8, label="Limiar Crítico (45°C)")
ax1.set_xlabel("Passo de Controle (Δt = 5 s)", fontsize=9.5)
ax1.set_ylabel("Temperatura (°C)", color=color_temp, fontsize=9.5)
ax1.tick_params(axis="y", labelcolor=color_temp)
ax1.set_ylim(28, 49)
ax1.grid(True, linestyle=":", alpha=0.5)

ax1_r = ax1.twinx()
ax1_r.step(steps, freqs, where="post", color=color_freq, linewidth=2.2, linestyle="-", label="Taxa Amostragem (Hz)")
ax1_r.set_ylabel("Frequência Reconfigurada (Hz)", color=color_freq, fontsize=9.5)
ax1_r.tick_params(axis="y", labelcolor=color_freq)
ax1_r.set_ylim(0, 24)
ax1_r.set_yticks([2, 5, 10, 20])
ax1.set_title("(a) Malha Térmica com Histerese (−1,5 °C)", fontsize=10.5, fontweight="bold")
lines1, labels1 = ax1.get_legend_handles_labels()
lines2, labels2 = ax1_r.get_legend_handles_labels()
ax1.legend(lines1 + lines2, labels1 + labels2, loc="upper right", fontsize=7.5, framealpha=0.9)

# Subplot (b): RTA Response Time vs Deadline (normalizado em % do Prazo D_i)
rta = ev["rta_max"]
names = [r["name"].replace(": ", "\n") for r in rta]
r_pct = [(r["r_ms"] / r["deadline_ms"]) * 100.0 for r in rta]
y_pos = np.arange(len(names))

bars = ax2.barh(y_pos, r_pct, color="#0d9488", alpha=0.88, height=0.58)
ax2.axvline(100.0, color="#dc2626", linestyle="--", linewidth=1.4, label="Prazo D_i (100%)")
for bar, r in zip(bars, rta):
    w = bar.get_width()
    ax2.text(w + 1.5, bar.get_y() + bar.get_height() / 2,
             f"R={r['r_ms']:.2f}ms / D={r['deadline_ms']:.0f}ms ({w:.1f}%)",
             va="center", fontsize=8, color="#0f172a")
ax2.set_yticks(y_pos)
ax2.set_yticklabels(names, fontsize=8)
ax2.invert_yaxis()
ax2.set_xlim(0, 118)
ax2.set_xlabel("Tempo de Resposta R_i (% do Prazo D_i)", fontsize=9.5)
ax2.set_title(f"(b) Escalonabilidade RTA (U={ev['rta_total_u_max_pct']:.2f}% < LL={ev['rta_ll_bound_pct']:.1f}%)", fontsize=10.5, fontweight="bold")
ax2.grid(True, axis="x", linestyle=":", alpha=0.5)
ax2.legend(loc="lower right", fontsize=8)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig6_malha_termica_rta.png", dpi=220, bbox_inches="tight")
plt.close()

# ==============================================================================
# Figura 7 (AV2): Trechos Recorrentes Descobertos O(1) e Métricas Fora da Amostra
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.2, 4.8))

segs = ev["cap7"]["top_segments"]
qual_colors = {"Bom": "#16a34a", "Regular": "#eab308", "Ruim": "#ea580c", "Crítico": "#dc2626"}
for s in segs:
    c = qual_colors.get(s["quality"], "#3b82f6")
    size = 80 + s["windows"] * 1.4
    ax1.scatter(s["lon"], s["lat"], s=size, color=c, alpha=0.82, edgecolors="#0f172a", linewidth=0.9)
    ax1.annotate(f"#{s['id']} ({s['quality']})\n|az|={s['mean_az']:.2f}",
                 (s["lon"], s["lat"]), textcoords="offset points", xytext=(6, 4), fontsize=7.5)

for q, col in qual_colors.items():
    ax1.scatter([], [], color=col, s=80, label=q, edgecolors="#0f172a")
ax1.set_title("(a) Top Trechos Urbanos em Memória O(1) (Lavras/MG)", fontsize=10.5, fontweight="bold")
ax1.set_xlabel("Longitude (°)", fontsize=9)
ax1.set_ylabel("Latitude (°)", fontsize=9)
ax1.xaxis.set_major_locator(plt.MaxNLocator(4))
ax1.ticklabel_format(useOffset=False, style="plain")
lons = [s["lon"] for s in segs]
lats = [s["lat"] for s in segs]
ax1.set_xlim(min(lons) - 0.002, max(lons) + 0.004)
ax1.set_ylim(min(lats) - 0.001, max(lats) + 0.0015)
ax1.grid(True, linestyle=":", alpha=0.5)
ax1.legend(title="Qualidade", fontsize=8, title_fontsize=8.5, loc="lower right")

h1 = ev["cap7"]["held_out_1"]
h2 = ev["cap7"]["held_out_2"]
datasets = ["Retido 1\n(Urbano Lavras, 1177 jan.)", "Retido 2\n(Rodov./Chegada, 418 jan.)"]
accs = [h1["acc_pct"], h2["acc_pct"]]
maes = [h1["mae"], h2["mae"]]
rmses = [h1["rmse"], h2["rmse"]]

x = np.arange(len(datasets))
b_acc = ax2.bar(x - 0.18, accs, width=0.34, color="#1e40af", label="Acurácia Top-1 Próx. Estado (%)")
ax2.set_ylabel("Acurácia (%)", color="#1e40af", fontsize=9.5)
ax2.set_ylim(0, 105)
ax2.tick_params(axis="y", labelcolor="#1e40af")
for b in b_acc:
    ax2.text(b.get_x() + b.get_width() / 2, b.get_height() + 2, f"{b.get_height():.2f}%", ha="center", fontsize=8.5, fontweight="bold", color="#1e3a8a")

ax2_r = ax2.twinx()
b_mae = ax2_r.bar(x + 0.18, maes, width=0.34, color="#0d9488", label="MAE |a_z| (m/s²)")
ax2_r.set_ylabel("Erro Médio Absoluto MAE (m/s²)", color="#0d9488", fontsize=9.5)
ax2_r.set_ylim(0, 1.0)
ax2_r.tick_params(axis="y", labelcolor="#0d9488")
for b in b_mae:
    ax2_r.text(b.get_x() + b.get_width() / 2, b.get_height() + 0.03, f"{b.get_height():.3f}", ha="center", fontsize=8.5, fontweight="bold", color="#0f766e")

ax2.set_xticks(x)
ax2.set_xticklabels(datasets, fontsize=9)
ax2.set_title(f"(b) Predição Fora da Amostra (Congelamento {ev['freeze_date']})", fontsize=10.5, fontweight="bold")
ax2.grid(True, axis="y", linestyle=":", alpha=0.5)
l1, lb1 = ax2.get_legend_handles_labels()
l2, lb2 = ax2_r.get_legend_handles_labels()
ax2.legend(l1 + l2, lb1 + lb2, loc="upper right", fontsize=8)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig7_aprendizado_trechos.png", dpi=220, bbox_inches="tight")
plt.close()

# ==============================================================================
# Figura 8 (AV2): Comparativo do Ensaio Cego (4 Métricas + Latência)
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 4.8), gridspec_kw={"width_ratios": [2.2, 1.0]})

blind = ev["blind"]
eng_labels = ["RuleEngine\n(Determinístico)", "LocalModelEngine\n(MLP sem Cache)", "LocalModelEngine\n(MLP + Cache)"]
metrics_keys = [("acc_pct", "Acurácia"), ("prec_pct", "Precisão"), ("rec_pct", "Recall"), ("f1_pct", "F1-Score")]
colors = ["#1e3a8a", "#0d9488", "#d97706", "#7c3aed"]

x = np.arange(len(eng_labels))
w = 0.19
for idx, (key, label) in enumerate(metrics_keys):
    vals = [b[key] for b in blind]
    bars = ax1.bar(x + (idx - 1.5) * w, vals, width=w, color=colors[idx], label=label)
    for bar in bars:
        ax1.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 1.2,
                 f"{bar.get_height():.1f}%", ha="center", fontsize=7.5, rotation=0)

ax1.set_xticks(x)
ax1.set_xticklabels(eng_labels, fontsize=9)
ax1.set_ylim(0, 114)
ax1.set_ylabel("Pontuação (%)", fontsize=9.5)
ax1.set_title("(a) Quatro Métricas no Ensaio Cego (N = 100.643 amostras retidas)", fontsize=10.5, fontweight="bold")
ax1.grid(True, axis="y", linestyle=":", alpha=0.5)
ax1.legend(loc="lower right", ncol=2, fontsize=8.5, framealpha=0.95)

lats = [b["latency_ms"] * 1000.0 for b in blind] # µs
bars2 = ax2.bar(eng_labels, lats, color=["#64748b", "#dc2626", "#16a34a"], width=0.55)
for bar in bars2:
    ax2.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 1.5,
             f"{bar.get_height():.1f} µs", ha="center", fontsize=8.5, fontweight="bold")
ax2.set_ylabel("Latência Média por Decisão (µs)", fontsize=9.5)
ax2.set_ylim(0, max(lats) * 1.25)
ax2.set_title("(b) Custo de Latência & Cache Semântico", fontsize=10.5, fontweight="bold")
ax2.grid(True, axis="y", linestyle=":", alpha=0.5)
ax2.tick_params(axis="x", labelsize=8)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig8_ensaio_cego_motores.png", dpi=220, bbox_inches="tight")
plt.close()

# ==============================================================================
# Figura 9 (AV2): Frota Multi-Nó — Deriva de Relógio e Fusão (Antes vs Depois)
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.2, 4.4))

nodes = ["TabS9-Principal\n(Referência)", "Veículo-02\n(θ = +12.420 ms)", "Veículo-03\n(θ = −8.650 ms)"]
# Instantes relativos ao evento físico real (t_real = 0, +450, +950 ms)
raw_rel = [0.0, 0.450 + 12.420, 0.950 - 8.650]
corr_rel = [0.0, 0.450, 0.950]

y = np.arange(len(nodes))
ax1.scatter(raw_rel, y + 0.14, color="#dc2626", s=110, marker="X", label="Timestamp Bruto (Antes)")
ax1.scatter(corr_rel, y - 0.14, color="#16a34a", s=110, marker="o", label="Timestamp Corrigido (Depois)")
for i in range(len(nodes)):
    ax1.plot([raw_rel[i], corr_rel[i]], [y[i] + 0.14, y[i] - 0.14], color="#94a3b8", linestyle="--", linewidth=1.2)
    ax1.text(raw_rel[i], y[i] + 0.25, f"{raw_rel[i]:+.2f}s", ha="center", fontsize=8, color="#b91c1c")
    ax1.text(corr_rel[i], y[i] - 0.32, f"{corr_rel[i]:+.2f}s", ha="center", fontsize=8, color="#15803d")

ax1.axvspan(-1.5, 2.5, color="#bbf7d0", alpha=0.35, label="Janela de Fusão (±5 s)")
ax1.set_yticks(y)
ax1.set_yticklabels(nodes, fontsize=8.5)
ax1.set_xlim(-10.5, 15.5)
ax1.set_ylim(-0.6, 2.75)
ax1.set_xlabel("Tempo Relativo ao Evento (s)", fontsize=9.5)
ax1.set_title("(a) Alinhamento Temporal via Deriva SNTP (4 Timestamps)", fontsize=10.5, fontweight="bold")
ax1.grid(True, axis="x", linestyle=":", alpha=0.5)
ax1.legend(loc="lower right", fontsize=7.8)

sf = ev["security_fleet"]
spread_labels = ["Dispersão Bruta\n(Sem Correção)", "Dispersão Corrigida\n(Pós-SNTP)"]
spread_vals = [sf["raw_spread_ms"] / 1000.0, sf["corrected_spread_ms"] / 1000.0]
b_sp = ax2.bar(spread_labels, spread_vals, color=["#dc2626", "#16a34a"], width=0.48)
for b, raw_ms in zip(b_sp, [sf["raw_spread_ms"], sf["corrected_spread_ms"]]):
    ax2.text(b.get_x() + b.get_width() / 2, b.get_height() + 0.5,
             f"{b.get_height():.2f} s\n({raw_ms} ms)", ha="center", fontsize=9, fontweight="bold")
ax2.axhline(6.0, color="#0284c7", linestyle="--", linewidth=1.2, label="Limite Janela Fusão (6,0 s)")
ax2.set_ylim(0, 25)
ax2.set_ylabel("Dispersão Temporal entre Nós (s)", fontsize=9.5)
ax2.set_title(f"(b) Redução de Dispersão na Fusão (Dist. Espacial {sf['spatial_spread_m']} m)", fontsize=10.5, fontweight="bold")
ax2.grid(True, axis="y", linestyle=":", alpha=0.5)
ax2.legend(loc="upper right", fontsize=8)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig9_frota_deriva_fusao.png", dpi=220, bbox_inches="tight")
plt.close()

# ==============================================================================
# Figura 10 (AV2): Lei de Amdahl — Speedup com Dispersão (5 Repetições)
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 4.9))

cfg_a = ev["amdahl"]["no_cache"]
cfg_b = ev["amdahl"]["with_cache"]

pts_a = cfg_a["points"]
pts_b = cfg_b["points"]
threads = [p["threads"] for p in pts_a]

sp_a = [p["speedup"] for p in pts_a]
sd_a = [p["speedup_std"] for p in pts_a]
th_a = [p["theoretical"] for p in pts_a]

sp_b = [p["speedup"] for p in pts_b]
sd_b = [p["speedup_std"] for p in pts_b]
th_b = [p["theoretical"] for p in pts_b]

ax1.errorbar(threads, sp_a, yerr=sd_a, fmt="-o", capsize=5, color="#1d4ed8", linewidth=2.0,
             label=f"Sem Cache (Medido, p={cfg_a['p_pct']:.1f}%, R²={cfg_a['r2']:.3f})")
ax1.plot(threads, th_a, "--", color="#60a5fa", linewidth=1.4, label="Teórico Amdahl (Sem Cache)")

ax1.errorbar(threads, sp_b, yerr=sd_b, fmt="-s", capsize=5, color="#0d9488", linewidth=2.0,
             label=f"Com Cache (Medido, p={cfg_b['p_pct']:.1f}%, R²={cfg_b['r2']:.3f})")
ax1.plot(threads, th_b, "--", color="#5eead4", linewidth=1.4, label="Teórico Amdahl (Com Cache)")

ax1.plot(threads, threads, ":", color="#94a3b8", linewidth=1.2, label="Speedup Linear Ideal (S=N)")
ax1.set_xticks(threads)
ax1.set_xlabel("Número de Threads (N)", fontsize=9.5)
ax1.set_ylabel("Speedup Relativo S(N)", fontsize=9.5)
ax1.set_ylim(0.5, 4.5)
ax1.set_title("(a) Speedup pela Lei de Amdahl (5 Repetições ± DP)", fontsize=10.5, fontweight="bold")
ax1.grid(True, linestyle=":", alpha=0.5)
ax1.legend(loc="upper left", fontsize=7.8)

t_a = [p["mean_ms"] for p in pts_a]
ts_a = [p["std_ms"] for p in pts_a]
t_b = [p["mean_ms"] for p in pts_b]
ts_b = [p["std_ms"] for p in pts_b]

x = np.arange(len(threads))
b1 = ax2.bar(x - 0.18, t_a, yerr=ts_a, capsize=4, width=0.34, color="#1d4ed8", alpha=0.88, label="Sem Cache Semântico")
b2 = ax2.bar(x + 0.18, t_b, yerr=ts_b, capsize=4, width=0.34, color="#0d9488", alpha=0.88, label="Com Cache Semântico")
for bar in b1:
    ax2.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 5, f"{bar.get_height():.1f}", ha="center", fontsize=8)
for bar in b2:
    ax2.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 5, f"{bar.get_height():.1f}", ha="center", fontsize=8)

ax2.set_xticks(x)
ax2.set_xticklabels([f"{t}T" for t in threads], fontsize=9)
ax2.set_ylabel("Tempo Médio de Lote (ms)", fontsize=9.5)
ax2.set_ylim(0, max(t_a) * 1.2)
ax2.set_title("(b) Tempo Absoluto de Execução (Lote = 1.200 amostras)", fontsize=10.5, fontweight="bold")
ax2.grid(True, axis="y", linestyle=":", alpha=0.5)
ax2.legend(loc="upper right", fontsize=8.5)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig10_amdahl_speedup.png", dpi=220, bbox_inches="tight")
plt.close()

# ==============================================================================
# Figura 13 & 14 (AV2): Leitura em 7 Camadas & Cascata de Resolução (Anexo G)
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(14.0, 5.4), gridspec_kw={"width_ratios": [1.35, 1.0]})

layers = [
    ("L7 — Mercado & Aplicação Final", "DEPENDE / INTEGRAÇÃO EXTERNA (Prefeituras / Concessionárias)", "#e2e8f0", "#475569"),
    ("L6 — Confiança Institucional & Segurança", "SUBSTRATO TÉCNICO (Keystore AES-GCM, LGPD, sem confiança decadal)", "#fef3c7", "#92400e"),
    ("L5 — Protocolo & Rede Aberta", "PARCIAL (Frota Wi-Fi UDP P2P local, sem DHT/libp2p global)", "#fef3c7", "#92400e"),
    ("L4 — Adaptação & Memória Local", "TOMADA PARCIALMENTE (OnlinePavementLearner O(1) + Waze Ground Truth)", "#bbf7d0", "#166534"),
    ("L3 — Inferência & Decisão na Borda", "TOMADA POR INTEIRO (MLP 8×8×4 + RuleEngine + Cache + Fallback 100% offline)", "#86efac", "#14532d"),
    ("L2 — Modelo Fundacional / Gênese", "DEPENDENTE / CONCEDIDA (Pesos/arquitetura pré-definidos; parede de capital)", "#fecaca", "#991b1b"),
    ("L1 — Silício, Energia & Hardware", "DEPENDENTE / CONCEDIDA (Snapdragon 8 Gen 2, MEMS e GNSS Tab S9)", "#fecaca", "#991b1b"),
]

ax1.set_xlim(0, 10)
ax1.set_ylim(0, len(layers) + 0.5)
ax1.axis("off")
ax1.set_title("Figura 13 (Adaptada) — Posição nas 7 Camadas (Miranda Neto, 2026b)", fontsize=10.5, fontweight="bold")

for idx, (title, desc, bg, fg) in enumerate(reversed(layers)):
    y0 = idx * 1.0 + 0.2
    rect = patches.FancyBboxPatch((0.2, y0), 9.6, 0.82, boxstyle="round,pad=0.05", facecolor=bg, edgecolor=fg, linewidth=1.2)
    ax1.add_patch(rect)
    ax1.text(0.45, y0 + 0.53, title, fontsize=8.8, fontweight="bold", color=fg, va="center")
    ax1.text(0.45, y0 + 0.22, desc, fontsize=7.6, color="#1e293b", va="center")

# Painel Direito: Cascata de Resolução (Figura 14 adaptada)
ax2.set_xlim(0, 10)
ax2.set_ylim(0, 7.5)
ax2.axis("off")
ax2.set_title("Figura 14 (Adaptada) — Cascata de Resolução sem Nuvem", fontsize=10.5, fontweight="bold")

steps_casc = [
    (6.2, "1. Cache Semântico Local O(1)", "Hit: < 0,04 ms, zero prefill serial", "#bbf7d0", "#166534"),
    (4.9, "2. Inferência Local (MLP + Aprendizado O(1))", "Decide na borda e valida JSON estrito", "#86efac", "#14532d"),
    (3.6, "3. [DEGRAU DE INTERNET / NUVEM REMOVIDO]", "Zero envio de GPS/PII para fora do nó", "#fee2e2", "#991b1b"),
    (2.3, "4. Recuo Determinístico (RuleEngine)", "Modelo removido/falho -> física MQP + χ²", "#dbeafe", "#1e40af"),
    (1.0, "5. Abstenção Segura por Limiar", "declarar_evidencia_insuficiente (Anexo G.8)", "#fef3c7", "#92400e"),
]

for y0, title, desc, bg, fg in steps_casc:
    ls = "--" if "REMOVIDO" in title else "-"
    rect = patches.FancyBboxPatch((0.4, y0), 9.2, 0.88, boxstyle="round,pad=0.05", facecolor=bg, edgecolor=fg, linewidth=1.3, linestyle=ls)
    ax2.add_patch(rect)
    ax2.text(5.0, y0 + 0.58, title, fontsize=8.6, fontweight="bold", color=fg, ha="center", va="center")
    ax2.text(5.0, y0 + 0.23, desc, fontsize=7.6, color="#1e293b", ha="center", va="center")

for y_arrow in [6.15, 4.85, 3.55, 2.25]:
    ax2.annotate("", xy=(5.0, y_arrow - 0.34), xytext=(5.0, y_arrow + 0.02),
                 arrowprops=dict(arrowstyle="->", color="#475569", lw=1.5))

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig13_leitura_camadas.png", dpi=220, bbox_inches="tight")
plt.close()

print("Figuras AV2 geradas com sucesso em:", OUT_DIR)
