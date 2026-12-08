"""
Gera figuras técnicas da campanha de campo longitudinal AV2 (2026-12-07):
pavement_log_20261207_083634.csv (160,42 km, 2h00m57s, 356.281 amostras reais).

Saídas em docs/figuras/:
  - av2_fig11_viagem_160km_mapa_perfil.png
  - av2_fig12_viagem_160km_validacao_camadas.png
"""

import json
import math
from pathlib import Path
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parent.parent
CSV_PATH = ROOT / "concerns" / "logs_campo" / "pavement_log_20261207_083634.csv"
EVIDENCE_PATH = ROOT / "concerns" / "av2_evidence.json"
OUT_DIR = ROOT / "docs" / "figuras"
OUT_DIR.mkdir(parents=True, exist_ok=True)

plt.rcParams["font.sans-serif"] = "DejaVu Sans"
plt.rcParams["axes.edgecolor"] = "#334155"
plt.rcParams["axes.linewidth"] = 0.85

df = pd.read_csv(CSV_PATH)
with open(EVIDENCE_PATH, "r", encoding="utf-8") as f:
    ev = json.load(f)

t0 = int(df["timestamp"].iloc[0])
df["min_elapsed"] = (df["timestamp"] - t0) / 60000.0
df["speed_kmh"] = df["speed"] * 3.6
df["abs_az"] = df["z_accel"].abs()

# Downsample to 1 Hz for clean geospatial trace & time-series plotting
df["sec_bin"] = (df["timestamp"] - t0) // 1000
df_1hz = df.groupby("sec_bin").agg(
    min_elapsed=("min_elapsed", "first"),
    lat=("lat", "first"),
    lon=("lon", "first"),
    speed_kmh=("speed_kmh", "mean"),
    max_abs_az=("abs_az", "max"),
).reset_index()

# Manual Waze episodes
non_none = df[df["manual_label"] != "NONE"].copy()
non_none["ep"] = (
    (non_none["timestamp"].diff().fillna(999999) > 3000)
    | (non_none["manual_label"] != non_none["manual_label"].shift())
).cumsum()

waze_eps = []
for ep_id, g in non_none.groupby("ep"):
    te = int(g["timestamp"].iloc[0])
    win = df[(df["timestamp"] >= te - 2500) & (df["timestamp"] <= int(g["timestamp"].iloc[-1]) + 500)]
    waze_eps.append({
        "id": int(ep_id),
        "label": g["manual_label"].iloc[0],
        "min_elapsed": (te - t0) / 60000.0,
        "lat": float(g["lat"].iloc[0]),
        "lon": float(g["lon"].iloc[0]),
        "peak_az": float(win["abs_az"].max()),
        "speed_kmh": float(g["speed_kmh"].mean()),
    })

# Severe distinct physical impacts (|az| >= 12 m/s², separated by >= 5s)
sev_df = df[df["abs_az"] >= 12.0].copy()
sev_df["cluster"] = (sev_df["timestamp"].diff().fillna(999999) > 5000).cumsum()
sev_pts = []
for cid, g in sev_df.groupby("cluster"):
    row = df.loc[g["abs_az"].idxmax()]
    sev_pts.append({
        "lat": float(row["lat"]),
        "lon": float(row["lon"]),
        "min_elapsed": float(row["min_elapsed"]),
        "abs_az": float(row["abs_az"]),
        "speed_kmh": float(row["speed_kmh"]),
    })

# ==============================================================================
# Figura 11: Mapa da Rota (160,42 km) + Perfil Temporal de Velocidade e Impactos
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.8, 5.0), gridspec_kw={"width_ratios": [1.0, 1.38]})

sc = ax1.scatter(
    df_1hz["lon"], df_1hz["lat"],
    c=df_1hz["speed_kmh"], cmap="viridis", s=5, alpha=0.85, zorder=2
)
cb = plt.colorbar(sc, ax=ax1, fraction=0.046, pad=0.03)
cb.set_label("Velocidade GPS (km/h)", fontsize=8.5)
cb.ax.tick_params(labelsize=8)

# Severe impacts
ax1.scatter(
    [p["lon"] for p in sev_pts], [p["lat"] for p in sev_pts],
    c="#dc2626", s=38, marker="o", edgecolors="white", linewidth=0.6,
    label=f"Impactos severos |az|≥12 m/s² ({len(sev_pts)})", zorder=4
)

# Waze markers
waze_lons = [w["lon"] for w in waze_eps]
waze_lats = [w["lat"] for w in waze_eps]
ax1.scatter(
    waze_lons, waze_lats,
    c="#f59e0b", s=95, marker="^", edgecolors="#0f172a", linewidth=0.9,
    label="Marcações Waze em campo (5)", zorder=5
)
offsets = {1: (8, 2), 2: (8, -2), 3: (-46, -2), 4: (-48, 3), 5: (10, -6)}
for w in waze_eps:
    tag = "Lomb." if w["label"] == "SPEED_BUMP" else "Irreg."
    ox, oy = offsets.get(w["id"], (6, 2))
    ax1.annotate(
        f"W{w['id']} ({tag})", (w["lon"], w["lat"]),
        textcoords="offset points", xytext=(ox, oy),
        fontsize=7.3, fontweight="bold", color="#92400e",
        bbox=dict(boxstyle="round,pad=0.16", fc="#fef3c7", ec="#d97706", alpha=0.92, lw=0.6),
        zorder=6
    )

# Start and End labels
ax1.scatter([df["lon"].iloc[0]], [df["lat"].iloc[0]], c="#16a34a", s=95, marker="s", edgecolors="#0f172a", zorder=6)
ax1.annotate("Início (08:36)\nReg. Divinópolis", (df["lon"].iloc[0], df["lat"].iloc[0]),
             textcoords="offset points", xytext=(-96, -12), fontsize=7.6, fontweight="bold", color="#166534",
             bbox=dict(boxstyle="round,pad=0.2", fc="#dcfce7", ec="#16a34a", lw=0.7))

ax1.scatter([df["lon"].iloc[-1]], [df["lat"].iloc[-1]], c="#1d4ed8", s=95, marker="D", edgecolors="#0f172a", zorder=6)
ax1.annotate("Chegada (10:37)\nLavras/MG", (df["lon"].iloc[-1], df["lat"].iloc[-1]),
             textcoords="offset points", xytext=(-92, 18), fontsize=7.6, fontweight="bold", color="#1e3a8a",
             bbox=dict(boxstyle="round,pad=0.2", fc="#dbeafe", ec="#1d4ed8", lw=0.7))

ax1.set_title("(a) Trajeto Real 160,42 km • 7.011 Fixes GPS (0 saltos)", fontsize=10.2, fontweight="bold")
ax1.set_xlabel("Longitude (°)", fontsize=9)
ax1.set_ylabel("Latitude (°)", fontsize=9)
ax1.xaxis.set_major_locator(plt.MaxNLocator(4))
ax1.ticklabel_format(useOffset=False, style="plain")
ax1.tick_params(labelsize=8)
ax1.set_xlim(df_1hz["lon"].min() - 0.08, df_1hz["lon"].max() + 0.12)
ax1.set_ylim(df_1hz["lat"].min() - 0.08, df_1hz["lat"].max() + 0.08)
ax1.grid(True, linestyle=":", alpha=0.5)
ax1.legend(loc="center left", fontsize=7.4, framealpha=0.94)

# Panel (b): Velocity & Peak Vertical Acceleration over 121 min
ax2.fill_between(df_1hz["min_elapsed"], df_1hz["speed_kmh"], color="#dbeafe", alpha=0.55)
l_sp, = ax2.plot(df_1hz["min_elapsed"], df_1hz["speed_kmh"], color="#1d4ed8", linewidth=1.2, label="Velocidade GPS (km/h)")
ax2.set_xlabel("Tempo Decorrido da Viagem (minutos)", fontsize=9)
ax2.set_ylabel("Velocidade GPS (km/h)", color="#1d4ed8", fontsize=9)
ax2.tick_params(axis="y", labelcolor="#1d4ed8", labelsize=8.5)
ax2.set_ylim(0, 154)
ax2.set_xlim(0, 123)
ax2.grid(True, linestyle=":", alpha=0.5)

ax2_r = ax2.twinx()
l_az, = ax2_r.plot(df_1hz["min_elapsed"], df_1hz["max_abs_az"], color="#dc2626", linewidth=0.85, alpha=0.78, label="Pico |a_z| em 1 s (m/s²)")
ax2_r.axhline(6.0, color="#991b1b", linestyle=":", linewidth=0.9, alpha=0.7, label="Ref. Choque Severo (6 m/s²)")
ax2_r.set_ylabel("Pico Aceleração Vertical |a_z| (m/s²)", color="#dc2626", fontsize=9)
ax2_r.tick_params(axis="y", labelcolor="#dc2626", labelsize=8.5)
ax2_r.set_ylim(0, 48)

for i, w in enumerate(waze_eps):
    ax2.axvline(w["min_elapsed"], color="#d97706", linestyle="--", linewidth=1.1, alpha=0.85,
                label="Marcação Manual Waze" if i == 0 else None)
    x_lbl = w["min_elapsed"] - 4.8 if w["id"] == 5 else w["min_elapsed"] + 0.9
    ax2.text(x_lbl, 123, f"W{w['id']}", fontsize=7.6, fontweight="bold", color="#b45309",
             bbox=dict(boxstyle="round,pad=0.12", fc="#fef3c7", ec="#d97706", lw=0.5, alpha=0.9))

# Annotate highway vs urban transition
ax2.axvspan(100, 123, color="#fef9c3", alpha=0.35)
ax2.text(101.2, 97, "Zona Urbana\nLavras/MG\n(revisita AV1)", fontsize=7.4, color="#854d0e", fontweight="bold")

ax2.set_title("(b) Série Contínua 2h01m • 356.281 amostras (49,1 Hz) & 119 Alertas AES-GCM", fontsize=10.2, fontweight="bold")
h1, lb1 = ax2.get_legend_handles_labels()
h2, lb2 = ax2_r.get_legend_handles_labels()
ax2.legend(h1 + h2, lb1 + lb2, loc="upper center", ncol=2, fontsize=7.4, framealpha=0.95)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig11_viagem_160km_mapa_perfil.png", dpi=220, bbox_inches="tight")
plt.close()

# ==============================================================================
# Figura 12: Validação Fora da Distribuição (160 km) — 3 Camadas + Cap. 7 O(1)
# ==============================================================================
fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.6, 4.7), gridspec_kw={"width_ratios": [1.35, 1.0]})

# Panel (a): 3-Layer comparison on 14.382 unseen 500ms windows from the 160 km trip
models = [
    "Camada 1 Pura\nMQP (χ² > 5,99)\nFP = 12.905",
    "Camada 3 Fallback\nRuleEngine\nFP = 198",
    "Camada 3 IA Local\nMLP (Pesos Congel.)\nFP = 56"
]
metrics_data = {
    "Acurácia": [10.18, 98.55, 99.61],
    "Precisão": [0.77, 34.00, 66.86],
    "Recall":   [88.50, 90.27, 100.00],
    "F1-Score": [1.52, 49.39, 80.14],
}
cols = ["#1e3a8a", "#0d9488", "#d97706", "#7c3aed"]
x = np.arange(len(models))
w = 0.19
for idx, (m_name, vals) in enumerate(metrics_data.items()):
    bars = ax1.bar(x + (idx - 1.5) * w, vals, width=w, color=cols[idx], label=m_name)
    for b in bars:
        h = b.get_height()
        ax1.text(b.get_x() + b.get_width() / 2, h + 1.4, f"{h:.1f}%", ha="center", fontsize=7.4, fontweight="bold")

ax1.set_xticks(x)
ax1.set_xticklabels(models, fontsize=8.5)
ax1.set_ylim(0, 114)
ax1.set_ylabel("Pontuação (%)", fontsize=9.2)
ax1.set_title("(a) Generalização na Viagem Inédita de 160 km (14.382 janelas • 80% Rodovia)", fontsize=10.0, fontweight="bold")
ax1.grid(True, axis="y", linestyle=":", alpha=0.5)
ax1.legend(loc="upper left", ncol=2, fontsize=8.0, framealpha=0.94)

# Panel (b): Cap. 7 Frozen Out-of-Sample Across Retido 1, Retido 2, and New 160 km Trip
h1_ev = ev["cap7"]["held_out_1"]
h2_ev = ev["cap7"]["held_out_2"]
ds_labels = [
    f"Retido 1 (AV1)\nUrbano • {h1_ev['windows']} jan.\n({h1_ev['revisited']} trechos)",
    f"Retido 2 (AV1)\nChegada • {h2_ev['windows']} jan.\n({h2_ev['revisited']} trecho)",
    "Nova Viagem (AV2)\n160 km • 7.143 jan.\n(49/64 trechos!)"
]
acc_vals = [h1_ev["acc_pct"], h2_ev["acc_pct"], 83.75]
mae_vals = [h1_ev["mae"], h2_ev["mae"], 0.2127]

x2 = np.arange(len(ds_labels))
b_acc = ax2.bar(x2 - 0.18, acc_vals, width=0.34, color="#1e40af", label="Acurácia Top-1 (%)")
ax2.set_ylabel("Acurácia Top-1 (%)", color="#1e40af", fontsize=9.2)
ax2.set_ylim(0, 106)
ax2.tick_params(axis="y", labelcolor="#1e40af", labelsize=8.5)
for b in b_acc:
    ax2.text(b.get_x() + b.get_width() / 2, b.get_height() + 2.0, f"{b.get_height():.2f}%",
             ha="center", fontsize=8.2, fontweight="bold", color="#1e3a8a")

ax2_r = ax2.twinx()
b_mae = ax2_r.bar(x2 + 0.18, mae_vals, width=0.34, color="#0d9488", label="MAE |a_z| (m/s²)")
ax2_r.set_ylabel("MAE |a_z| (m/s²)", color="#0d9488", fontsize=9.2)
ax2_r.set_ylim(0, 0.72)
ax2_r.tick_params(axis="y", labelcolor="#0d9488", labelsize=8.5)
for b in b_mae:
    ax2_r.text(b.get_x() + b.get_width() / 2, b.get_height() + 0.02, f"{b.get_height():.3f}",
               ha="center", fontsize=8.2, fontweight="bold", color="#0f766e")

ax2.set_xticks(x2)
ax2.set_xticklabels(ds_labels, fontsize=8.0)
ax2.set_title("(b) Aprendizado O(1) Congelado: Generalização 35 Dias Depois", fontsize=10.0, fontweight="bold")
ax2.grid(True, axis="y", linestyle=":", alpha=0.5)
l1, lb1 = ax2.get_legend_handles_labels()
l2, lb2 = ax2_r.get_legend_handles_labels()
ax2.legend(l1 + l2, lb1 + lb2, loc="upper right", fontsize=7.8, framealpha=0.94)

plt.tight_layout()
plt.savefig(OUT_DIR / "av2_fig12_viagem_160km_validacao_camadas.png", dpi=220, bbox_inches="tight")
plt.close()

print("Figuras da viagem de 160 km geradas com sucesso em:", OUT_DIR)
