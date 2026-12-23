# 🚌✈️🛸✨ Radar Rio Android — Ônibus GTFS-RT, Aviões ADS-B, Drones Remote ID & Modo Céu (Astronomia)

> **Extensão oficial para Android** do projeto **[Magnostico/radar-onibus-avioes-arduino](https://github.com/Magnostico/radar-onibus-avioes-arduino)**.  
> Reúne em um único app nativo AMOLED escuro (Kotlin + Jetpack Compose + Material 3) o **Radar 1 Hz de Ônibus (RJ) e Aviões ADS-B (até 180 km)**, o **Modo Céu (Astronomia)** e o novo **Modo Drones (OpenDroneID / Remote ID)** — os modos **Céu** e **Drones** funcionam em **qualquer lugar onde o usuário estiver** (GPS ou ponto escolhido no mapa), sem cidade fixa no código.

---

## 🔗 Relação com o Projeto Principal

| Recurso | Projeto Principal (PC + Arduino Uno) | Esta Extensão Android (`Radar Rio` v2.1.0) |
| :--- | :--- | :--- |
| **Ônibus GTFS-RT (RJ)** | Python + `gtfs-realtime-bindings` + Flask | Decodificador Protobuf nativo em Kotlin ([`GtfsRtDecoder.kt`](app/src/main/java/com/magnostico/radarrio/engine/GtfsRtDecoder.kt)) |
| **Map-Matching 2 Pistas (371)** | `CorridorMap` (`rotas_371.json`) | [`CorridorMap.kt`](app/src/main/java/com/magnostico/radarrio/engine/CorridorMap.kt) com `rotas_371.json` embutido em `assets/` |
| **Alcance Aéreo ADS-B** | `adsb.lol` (100 NM) + `OpenSky` (±1.0° × ±1.2°), raio até **180 km** | [`FlightRadarEngine.kt`](app/src/main/java/com/magnostico/radarrio/engine/FlightRadarEngine.kt) + enriquecimento `api.adsbdb.com` |
| **Modo Drones (Remote ID)** | — | Escuta passiva local OpenDroneID (BT4/BT5 LR + Wi-Fi Beacon + Wi-Fi NAN), Mapa, "Aponte o celular" e Alertas |
| **Modo Céu (Astronomia)** | — | Efemérides locais + SGP4 (ISS/Satélites) + Nuvens Open-Meteo + Meteoros + NeoWs + Bússola "Aponte o Celular" |
| **Alertas** | Display OLED SSD1306 + LED + Buzzer | HUD OLED virtual + Bipes/Sonar/Vibração ([`RadarAlertManager.kt`](app/src/main/java/com/magnostico/radarrio/alerts/RadarAlertManager.kt)) + Alertas de Céu e Drones |
| **Ponto de Referência** | `config_radar.json` | GPS do celular em 1 toque (**📍 Meu GPS**) ou toque em qualquer local no mapa (**📌 Mover**) |

---

## 🛸 Novidades na v2.1.0 — Modo Drones (Remote ID / OpenDroneID)

A nova aba **🛸 Drones** escuta passivamente, 100% no aparelho (sem internet nem servidor), os sinais públicos abertos **OpenDroneID (ASTM F3411 / ASD-STAN EN 4709-002)** — tendo como referência a especificação aberta `opendroneid/receiver-android` (Apache-2.0):

- **Transportes suportados (degradação graciosa conforme hardware e permissões):**
  - **Bluetooth 4 (Legacy)** e **Bluetooth 5 Long Range (Coded PHY)** (UUID `0xFFFA`, código de aplicação `0x0D`).
  - **Wi-Fi Beacon** (Vendor-Specific IE ID `221`, OUI `FA:0B:BC`, tipo `0x0D`, Android 11+).
  - **Wi-Fi NAN (Neighbor Awareness Network / Wi-Fi Aware)** com assinatura passiva em `org.opendroneid.remoteid`.
- **Decodificação local ([`OpenDroneIdDecoder.kt`](app/src/main/java/com/magnostico/radarrio/engine/drone/OpenDroneIdDecoder.kt)):**
  - `Basic ID` (número de série mascarado para privacidade: apenas últimos 4 caracteres, ex.: `••••3F9A`, e tipo de aeronave).
  - `Location / Vector` (latitude, longitude, altitude geodésica/barométrica, altura AGL, velocidade horizontal/vertical e rumo).
  - `System` (posição do piloto / ponto de decolagem) e `Self-ID`, além de `Message Pack (0xF)`.
- **Identificação no Mapa ([`RadarMapView.kt`](app/src/main/java/com/magnostico/radarrio/ui/components/RadarMapView.kt)):**
  - Ícone vetorial próprio de quadricóptero em verde-esmeralda girando conforme o rumo, com rótulo (`Drone · 320 m · alt 85 m · 12 m/s`), linha de trajetória recente e **marcador distinto de Piloto/Decolagem** ligado ao drone por linha tracejada.
  - Toque no drone abre o detalhe com série parcial, distância, altitude, velocidade, rumo, posição do piloto, RSSI, transporte, idade do pacote e tempo de acompanhamento.
- **Identificação unificada na Vista do Céu ("Aponte o celular" — [`SkyPointScreen.kt`](app/src/main/java/com/magnostico/radarrio/ui/screens/SkyPointScreen.kt)):**
  - Na mesma tela com bússola + inclinômetro, aparecem **Lua e Planetas** (dourado), **Satélites/ISS** (losango ciano), **Aviões ADS-B** (delta magenta) e **Drones Remote ID** (quadricóptero verde-esmeralda) na posição real (`azimute + elevação`).
  - Drones fora do campo de visão exibem **setas na borda da tela** indicando para onde virar, além do atalho **🧭 Ver no Céu** a partir da lista ou do mapa.
- **Ciclo de sinal e Alertas ([`DroneRadarEngine.kt`](app/src/main/java/com/magnostico/radarrio/engine/drone/DroneRadarEngine.kt) + [`DroneAlertNotifier.kt`](app/src/main/java/com/magnostico/radarrio/alerts/DroneAlertNotifier.kt)):**
  - Mostra RSSI e idade do último pacote; marca como **"Sinal perdido"** após **30 s** sem transmitir e remove após **2 minutos**.
  - Alerta sonoro/vibração (via `RadarAlertManager`, com opção silenciosa) + notificação Android 13+ ao detectar drone novo dentro do raio configurável (padrão **500 m**, ajustável de 100 m a 1,5 km), sem repetir enquanto o mesmo drone continuar detectado e exigindo ausência prolongada antes de alertar novamente.
- **Limitações honestas do Remote ID:**
  - Só detecta drones que transmitem o padrão público **OpenDroneID / Remote ID** (muitos DJI e modelos importados modernos). Drones caseiros, FPV montados ou antigos sem Remote ID não emitem esse sinal — quando nada é captado, o app informa *"Nenhum drone com Remote ID detectado por perto"*.
  - Alcance típico: centenas de metros até ~1 km em área aberta.
  - O Android limita varreduras Wi-Fi em segundo plano (*Wi-Fi scan throttling*: 4 a cada 2 min); a escuta Bluetooth continua em tempo real e a tela oferece um atalho opcional para as *Opções do desenvolvedor* do aparelho.

---

## ✨ Modo Céu (Astronomia)

A aba **🌙 Céu** funciona em **qualquer local do mundo** com fuso horário local:

- **Efemérides 100% locais e offline ([`SkyEphemeris.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/SkyEphemeris.kt)):** Sol, crepúsculos (civil/náutico/astronômico), hora dourada/azul, Lua (fase, iluminação %, distância, Superlua) e planetas (Mercúrio–Netuno).
- **Nota de Visibilidade 0–10 ([`VisibilityScorer.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/VisibilityScorer.kt)):** cruza escuridão, elevação, brilho vs. instrumento (**Olho nu / Binóculo / Telescópio**), Lua e nuvens hora a hora (**Open-Meteo**). Céu encoberto zera a nota e cancela alertas.
- **ISS e Satélites ([`Sgp4Propagator.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/Sgp4Propagator.kt) + [`CelesTrakClient.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/CelesTrakClient.kt)):** propagação SGP4 local com TLEs do CelesTrak em cache diário offline (ISS, Tiangong, Hubble, satélites brilhantes e trens Starlink).
- **Agenda 7 dias, Meteoros e Asteroides:** [`MeteorShowerCatalog.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/MeteorShowerCatalog.kt), [`NasaNeoClient.kt`](app/src/main/java/com/magnostico/radarrio/engine/sky/NasaNeoClient.kt) (classificação honesta) e alertas **WorkManager** com reavaliação de nuvens pré-evento.

---

## 🚌✈️ Modo Radar (Ônibus & Aviões)

- **Ícone Vetorial de Ônibus + Movimentação 60 FPS (VSync):** marcadores vetoriais com seta direcional, filtro anti-salto, histerese de corredor/perímetro e rastros aéreos ligados à cauda.
- **Seletor Instantâneo no Topo (`🚌 Só Ônibus` | `✈️ Só Aviões` | `🔀 Ambos`)** com enquadramento automático de câmera.
- **Radar Aéreo Ampliado (até 180 km):** `adsb.lol` + `OpenSky Network` + `adsbdb.com`, raio `1,5–50 km` e altitude `1–15 km`.
- **Mapa Nativo (osmdroid):** modo escuro **Dark Radar** (Google Ruas + filtro nativo de GPU sem API key), Google Ruas, Google Satélite e OpenStreetMap.

---

## 🏗️ Estrutura do Projeto

```text
app/src/main/
├── assets/
│   └── rotas_371.json                    # Geometria das 2 pistas da Av. Dom Hélder Câmara
├── java/com/magnostico/radarrio/
│   ├── MainActivity.kt                   # Navegação (Mapa, Ônibus, Aviões, Drones, Céu, Ajustes), GPS e permissões
│   ├── RadarViewModel.kt                 # StateFlow unificado (Radar 1 Hz + Céu + Drones Remote ID)
│   ├── data/
│   │   ├── Models.kt                     # Modelos de ônibus, voos, OLED e configuração
│   │   ├── SkyModels.kt                  # Modelos do Modo Céu
│   │   ├── DroneModels.kt                # Modelos de Drones Remote ID e mascaramento de série
│   │   └── ConfigStore.kt                # Persistência local e caches JSON offline
│   ├── engine/
│   │   ├── GtfsRtDecoder.kt              # Decodificador Protobuf GTFS-RT v2.0
│   │   ├── CorridorMap.kt                # Map-matching 2 pistas
│   │   ├── BusRadarEngine.kt             # Motor 1 Hz de ônibus
│   │   ├── FlightRadarEngine.kt          # Motor 1 Hz ADS-B 3D (até 180 km)
│   │   ├── RadarCoordinator.kt           # Orquestração Ônibus + Aviões + OLED
│   │   ├── GeoMath.kt                    # Haversine, azimute, bússola e projeção
│   │   ├── sky/                          # SkyEphemeris, VisibilityScorer, OpenMeteo, SGP4, CelesTrak, Meteoros, NeoWs, StarCatalog
│   │   └── drone/
│   │       ├── OpenDroneIdDecoder.kt     # Decodificador ASTM F3411 (BT4/BT5, Wi-Fi Beacon IE, Wi-Fi NAN)
│   │       ├── DroneRemoteIdScanner.kt   # Receptor passivo Bluetooth + Wi-Fi Beacon + Wi-Fi NAN
│   │       ├── DroneRadarEngine.kt       # Rastreamento local, elevação no céu, expiração 30s/2min e cooldown
│   │       └── DroneCoordinator.kt       # Orquestração 1 Hz local do Modo Drones
│   ├── alerts/
│   │   ├── RadarAlertManager.kt          # Bipes, sonar, alerta de drone e vibração
│   │   ├── DroneAlertNotifier.kt         # Notificações locais Android 13+ de drone próximo
│   │   ├── SkyAlertScheduler.kt          # Agendamento WorkManager anti-spam do Modo Céu
│   │   └── SkyAlertWorker.kt             # Reavaliação de nuvens pré-evento + notificações
│   └── ui/
│       ├── theme/Theme.kt                # Paleta escura AMOLED
│       ├── components/                   # RadarMapView (Ônibus + Aviões + Drones/Piloto), OledHudCard, SkyCharts
│       └── screens/                      # Map, Buses, Flights, Drones, Sky (Tonight, Agenda 7d, Point HUD), Settings
```

---

## 🚀 Como Compilar e Testar

```bash
# Rodar toda a suíte de testes unitários (Radar + Céu + Drones)
gradle testDebugUnitTest

# Compilar APK de release
gradle assembleRelease
```

### Testes Unitários Inclusos
- `RadarCoreTest`: `GeoMath`, `CorridorMap`, `GtfsRtDecoder` e defaults do radar aéreo.
- `SkyStage1Test` – `SkyStage4Test`: `VisibilityScorer`, fase da Lua em datas conhecidas, Sol/planetas globais, SGP4 da ISS, CelesTrak/Starlink, alertas WorkManager, chuvas de meteoros, NASA NeoWs e catálogo estelar nos dois hemisférios.
- `DroneStage1Test`, `DroneStage3Test`, `DroneStage4Test`: decodificação binária OpenDroneID (Basic ID, Location, System, Self-ID e Message Pack em BT/Wi-Fi Beacon/NAN), mascaramento de série, distância/azimute/elevação, expiração 30 s / 2 min, integração na vista do céu com aviões e astros, e cooldown de alertas de proximidade.

---

## 🔒 Privacidade e Segurança

- **Drones 100% passivo e local:** apenas escuta sinais públicos OpenDroneID; nunca tenta interferir, bloquear ou enviar comandos a nenhum drone; nenhum dado de drone detectado sai do aparelho.
- **Série mascarada:** o número de série completo nunca vai para log nem para telas — apenas os últimos 4 caracteres (`••••3F9A`).
- **Sem coordenadas pessoais nem segredos privados no código:** localização vem exclusivamente do GPS ou do toque no mapa e fica salva apenas localmente no aparelho.
