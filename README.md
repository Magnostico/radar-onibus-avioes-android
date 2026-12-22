# 🚌✈️✨ Radar Rio Android — Ônibus GTFS-RT, Aviões ADS-B 1 Hz & Modo Céu (Astronomia)

> **Extensão oficial para Android** do projeto **[Magnostico/radar-onibus-avioes-arduino](https://github.com/Magnostico/radar-onibus-avioes-arduino)**.  
> Reúne em um único app nativo AMOLED escuro (Kotlin + Jetpack Compose + Material 3) o **Radar 1 Hz de Ônibus (RJ) e Aviões ADS-B (até 180 km)** e o novo **Modo Céu (Astronomia)** — **100% genérico para qualquer cidade/local** onde o usuário estiver.

---

## 🔗 Relação com o Projeto Principal

Este aplicativo foi criado como uma **extensão mobile nativa** do projeto principal **[radar-onibus-avioes-arduino](https://github.com/Magnostico/radar-onibus-avioes-arduino)**, mantendo paridade de algoritmos e telemetria no modo Radar e expandindo com observação astronômica completa:

| Recurso | Projeto Principal (PC + Arduino Uno) | Esta Extensão Android (`Radar Rio` v2.0.0) |
| :--- | :--- | :--- |
| **Ônibus GTFS-RT (RJ)** | Python + `gtfs-realtime-bindings` + Flask | Decodificador Protobuf nativo em Kotlin ([`GtfsRtDecoder.kt`](app/src/main/java/com/magnostico/radarrio/engine/GtfsRtDecoder.kt)) |
| **Map-Matching 2 Pistas (371)** | `CorridorMap` (`rotas_371.json`) | [`CorridorMap.kt`](app/src/main/java/com/magnostico/radarrio/engine/CorridorMap.kt) com `rotas_371.json` embutido em `assets/` |
| **Alcance Aéreo ADS-B** | `adsb.lol` (100 NM) + `OpenSky` (±1.0° × ±1.2°), raio até **180 km** | [`FlightRadarEngine.kt`](app/src/main/java/com/magnostico/radarrio/engine/FlightRadarEngine.kt) + enriquecimento `api.adsbdb.com` |
| **Modo Céu (Astronomia)** | — | Efemérides locais + SGP4 (ISS/Satélites) + Nuvens Open-Meteo + Meteoros + NeoWs + Bússola "Aponte o Celular" |
| **Alertas** | Display OLED SSD1306 + LED + Buzzer | HUD OLED virtual + Bipes/Sonar/Vibração ([`RadarAlertManager.kt`](app/src/main/java/com/magnostico/radarrio/alerts/RadarAlertManager.kt)) + Alertas astronômicos via WorkManager |
| **Ponto de Referência** | `config_radar.json` | GPS do celular em 1 toque (**📍 Meu GPS**) ou toque em qualquer local no mapa (**📌 Mover**) |

---

## ✨ Novidades na v2.0.0 — Modo Céu (Astronomia)

O **Modo Céu** (nova aba **🌙 Céu**) funciona em **qualquer lugar do mundo** usando a localização do GPS do aparelho ou qualquer ponto escolhido no mapa + fuso horário local:

- **Efemérides 100% Locais e Offline ([`SkyEphemeris.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/SkyEphemeris.kt)):**
  - **Sol e Crepúsculos:** nascer/pôr do Sol, hora dourada, hora azul, crepúsculos civil (`-6°`), náutico (`-12°`) e astronômico (`-18°`).
  - **Lua:** fase em português, iluminação `%`, idade lunar, distância em km (com detecção de **Superlua**), nascer/pôr, azimute/elevação topocêntrica e trajetória na noite.
  - **Planetas (Mercúrio a Netuno):** elementos keplerianos JPL Standish (1800–2050), magnitude visual, elongação, nascer/pôr e melhor janela da noite (Mercúrio–Saturno marcados como *Olho nu*; Urano como *Binóculo*; Netuno como *Telescópio*).
- **Nota de Visibilidade 0 a 10 ([`VisibilityScorer.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/VisibilityScorer.kt)):**
  - Combina escuridão do céu, elevação (`<10°` baixo, `≥30°` ótimo), brilho vs. instrumento escolhido (**👁 Olho nu**, **🔭 Binóculo**, **🪐 Telescópio**), interferência da Lua e cobertura de nuvens hora a hora (**Open-Meteo**).
  - **Honestidade total:** céu encoberto (`≥85%` nuvens ou chuva alta) **zera a nota** e **cancela alertas**, nunca prometendo visibilidade sob nuvens.
- **ISS, Estações e Satélites Brilhantes ([`Sgp4Propagator.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/Sgp4Propagator.kt) + [`CelesTrakClient.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/CelesTrakClient.kt)):**
  - Propagação **SGP4** nativa no aparelho usando TLEs públicos do **CelesTrak** (cache local diário para uso offline).
  - Prevê passagens iluminadas pelo Sol nos próximos **7 dias** para **ISS**, **Tiangong (CSS Tianhe)**, **Hubble**, satélites brilhantes e **trens recentes de Starlink** — com horário de início/pico/fim, direções de entrada e saída, elevação máxima, magnitude e duração.
- **Agenda de 7 Dias, Chuvas de Meteoros & Asteroides:**
  - **Chuvas de Meteoros ([`MeteorShowerCatalog.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/MeteorShowerCatalog.kt)):** Quadrântidas, Líridas, Eta Aquáridas, Delta Aquáridas do Sul, Perseidas, Dracônidas, Orionídeas, Táuridas, Leônidas, Gemínidas e Úrsidas com cálculo dinâmico do radiante local, taxa efetiva/h e interferência lunar.
  - **Asteroides Próximos da Terra ([`NasaNeoClient.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/NasaNeoClient.kt)):** aproximações dos próximos 7 dias via API pública **NASA NeoWs** (`DEMO_KEY`, cache local de 12h) com classificação honesta (*Só informação* / *Telescópio* / *Binóculo*).
  - **Cometas:** estrutura pronta em `SkyComet` sem inventar dados quando não há cometa brilhante ativo confirmado.
- **Modo "Aponte o Celular" ([`SkyPointScreen.kt`](app/src/main/java/com/magnostico/radarrio/ui/screens/SkyPointScreen.kt) + [`StarCatalog.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/StarCatalog.kt)):**
  - Bússola + inclinômetro via `TYPE_ROTATION_VECTOR` (com fallback acelerômetro + magnetômetro) e correção automática de **declinação magnética** (`GeomagneticField`), além de modo manual por arraste.
  - Catálogo embutido das estrelas mais brilhantes e constelações clássicas (Cruzeiro do Sul, Órion, Escorpião, Centauro, Cão Maior, Touro, Gêmeos, Leão, Ursa Maior, Cassiopeia), mostrando o que está na mira e **seta de orientação** até qualquer alvo escolhido.
- **Detalhe do Objeto & Alertas Inteligentes ([`SkyAlertWorker.kt`](app/src/main/java/com/magnostico/radarrio/alerts/SkyAlertWorker.kt) + [`SkyAlertScheduler.kt`](app/src/main/java/com/magnostico/radarrio/alerts/SkyAlertScheduler.kt)):**
  - Gráfico nativo de **Elevação × Hora**, botão **"+ Me avise"**, e agendamento via **WorkManager** com antecedência configurável (padrão 15 min), limite anti-spam por noite, modo silencioso noturno e **reavaliação de nuvens antes de notificar**.

---

## 🚌✈️ Funcionalidades do Modo Radar (Ônibus & Aviões)

- **Ícone Vetorial de Ônibus + Movimentação 60 FPS (VSync):** marcadores vetoriais com seta direcional animada, filtro anti-salto, histerese de corredor/perímetro e rastros aéreos ligados à cauda.
- **Seletor Instantâneo no Topo (`🚌 Só Ônibus` | `✈️ Só Aviões` | `🔀 Ambos`)** com enquadramento automático de câmera.
- **Radar Aéreo Ampliado (até 180 km):** fusão `adsb.lol` + `OpenSky Network` + `adsbdb.com`, raio de alerta `1,5–50 km`, altitude `1–15 km` e bússola + elevação em tempo real.
- **Mapa Nativo (osmdroid):** modo escuro **Dark Radar** (Google Ruas + filtro nativo de GPU sem API key), Google Ruas, Google Satélite e OpenStreetMap.

---

## 🌐 Fontes de Dados Públicas (Todas Gratuitas e Sem Chaves Privadas)

| Domínio | Fonte Pública | Uso / Cache |
| :--- | :--- | :--- |
| **Sol, Lua, Planetas, Estrelas, Meteoros** | Cálculo local no aparelho (`SkyEphemeris`, `StarCatalog`, `MeteorShowerCatalog`) | 100% offline |
| **Nuvens e Tempo** | [Open-Meteo](https://open-meteo.com/) (sem chave) | Horário 7 dias (baixas/médias/altas, chuva, vento, umidade) + cache local |
| **ISS e Satélites** | [CelesTrak GP TLE](https://celestrak.org/) (sem chave) + SGP4 local | Atualização diária + cache offline |
| **Asteroides Próximos** | [NASA NeoWs](https://api.nasa.gov/) (chave pública `DEMO_KEY` documentada) | Cache local de 12h |
| **Ônibus / BRT (RJ)** | `dados.mobilidade.rio` (GTFS-RT público) | Polling 1 Hz com `ETag` |
| **Aviões (ADS-B)** | `api.adsb.lol`, `opensky-network.org`, `api.adsbdb.com` | Cache local de aeronaves/rotas |

---

## 🏗️ Estrutura do Projeto

```text
app/src/main/
├── assets/
│   └── rotas_371.json                    # Geometria das 2 pistas da Av. Dom Hélder Câmara
├── java/com/magnostico/radarrio/
│   ├── MainActivity.kt                   # Navegação (Mapa, Ônibus, Aviões, Céu, Ajustes), GPS e permissões
│   ├── RadarViewModel.kt                 # Ciclo de vida do Radar 1 Hz + Modo Céu via StateFlow
│   ├── data/
│   │   ├── Models.kt                     # Modelos de ônibus, voos, OLED e configuração
│   │   ├── SkyModels.kt                  # Modelos do Modo Céu (nuvens, planetas, satélites, meteoros, NEOs)
│   │   └── ConfigStore.kt                # Persistência local (SharedPreferences + caches JSON offline)
│   ├── engine/
│   │   ├── GtfsRtDecoder.kt              # Decodificador Protobuf GTFS-RT v2.0
│   │   ├── CorridorMap.kt                # Map-matching 2 pistas e projeção longitudinal
│   │   ├── BusRadarEngine.kt             # Motor 1 Hz de ônibus
│   │   ├── FlightRadarEngine.kt          # Motor 1 Hz ADS-B 3D (até 180 km)
│   │   ├── RadarCoordinator.kt           # Orquestração paralela + arbitragem OLED
│   │   ├── GeoMath.kt                    # Haversine, azimute, bússola e projeção (reaproveitado no Céu)
│   │   └── sky/
│   │       ├── SkyEphemeris.kt           # Efemérides locais (Sol, crepúsculos, Lua ELP-2000, Planetas JPL)
│   │       ├── VisibilityScorer.kt       # Nota de visibilidade 0–10 com veto de nuvens e frases em PT-BR
│   │       ├── OpenMeteoClient.kt        # Previsão horária de nuvens/tempo sem chave
│   │       ├── Sgp4Propagator.kt         # Propagador orbital SGP4 + previsor de passagens visíveis 7d
│   │       ├── CelesTrakClient.kt        # Coleta TLE (ISS, Tiangong, Hubble, visual, trens Starlink)
│   │       ├── MeteorShowerCatalog.kt    # Catálogo anual de chuvas de meteoros + radiante local
│   │       ├── NasaNeoClient.kt          # Aproximações de asteroides (NASA NeoWs) + classificação honesta
│   │       ├── StarCatalog.kt            # Catálogo de estrelas brilhantes + constelações + matemática de guia
│   │       └── SkyCoordinator.kt         # Orquestração assíncrona do Modo Céu e agenda 7 dias
│   ├── alerts/
│   │   ├── RadarAlertManager.kt          # Bipes, sonar, vibração e som suave do Modo Céu
│   │   ├── SkyAlertScheduler.kt          # Agendamento WorkManager com filtro anti-spam
│   │   └── SkyAlertWorker.kt             # Reavaliação de nuvens pré-evento + notificações Android 13+
│   └── ui/
│       ├── theme/Theme.kt                # Paleta escura AMOLED
│       ├── components/
│       │   ├── RadarMapView.kt           # Mapa osmdroid + filtro GPU Dark Radar + Canvas 60fps
│       │   ├── OledHudCard.kt            # Espelho virtual do display OLED
│       │   └── SkyCharts.kt              # Gráfico Elevação × Hora, selos de nota/instrumento e detalhe
│       └── screens/
│           ├── MapTabScreen.kt           # Aba Mapa
│           ├── BusesTabScreen.kt         # Aba Ônibus
│           ├── FlightsTabScreen.kt       # Aba Aviões
│           ├── SkyTabScreen.kt           # Aba Céu ("Hoje à noite" + filtro instrumento + alertas)
│           ├── SkyAgendaView.kt          # Sub-aba "Agenda 7 dias" (meteoros, asteroides, cometas)
│           ├── SkyPointScreen.kt         # Sub-aba "Aponte o celular" (bússola + inclinômetro + estrelas)
│           └── SettingsHistoryScreen.kt  # Aba Ajustes & Histórico
```

---

## 🚀 Como Compilar e Testar

```bash
# Rodar todos os testes unitários (Radar + Modo Céu Etapas 1 a 4)
gradle testDebugUnitTest

# Compilar APK de release
gradle assembleRelease
```

O APK gerado ficará em `app/build/outputs/apk/release/app-release.apk`.

### Testes Unitários Inclusos
- `RadarCoreTest`: `GeoMath`, `CorridorMap` (`rotas_371.json`), `GtfsRtDecoder` e defaults do radar aéreo.
- `SkyStage1Test`: `VisibilityScorer` (veto por nuvens, elevação, limite por instrumento, Lua), fase da Lua em datas conhecidas (eclipse/Lua Nova, Lua Cheia, Quarto Crescente), Sol/planetas em cidades distintas e parser Open-Meteo.
- `SkyStage2Test`: `Sgp4Propagator` com TLE real da ISS, previsão de passagens visíveis em 7 dias, curadoria CelesTrak/Starlink e anti-spam/veto do `SkyAlertScheduler`.
- `SkyStage3Test`: `MeteorShowerCatalog` (Gemínidas, Eta Aquáridas no Hemisfério Sul) e parser + classificação honesta da NASA NeoWs.
- `SkyStage4Test`: `StarCatalog` (visibilidade hemisférica de Acrux/Cruzeiro do Sul vs Polaris) e matemática de orientação com wrap 355°↔10°.

---

## 🔒 Privacidade

- Nenhuma coordenada pessoal fixa no código; no **Modo Céu**, todos os cálculos usam exclusivamente o ponto do GPS (**📍 Meu GPS**) ou o local escolhido no mapa (**📌 Mover**), salvo apenas localmente no aparelho.
- Coordenadas enviadas ao Open-Meteo são arredondadas para 2 casas decimais (~1 km).
- Nenhuma chave privada de API ou keystore é versionada no Git (apenas APIs públicas sem chave ou chave pública de demonstração documentada da NASA).
