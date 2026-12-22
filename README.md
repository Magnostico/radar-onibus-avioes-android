# 🚌✈️ Radar Rio Android — Extensão Mobile (Ônibus GTFS-RT + Aviões ADS-B 1 Hz)

> **Extensão oficial para Android** do projeto **[Magnostico/radar-onibus-avioes-arduino](https://github.com/Magnostico/radar-onibus-avioes-arduino)**.  
> Leva o motor completo de telemetria em tempo real (**1 Hz**) de ônibus do Rio de Janeiro (GTFS-RT) e aeronaves sobrevoando o estado (ADS-B até **180 km**) direto para o smartphone Android — **100% autônomo**, sem precisar de PC ou Arduino ligado.

---

## 🔗 Relação com o Projeto Principal

Este aplicativo foi criado como uma **extensão mobile nativa** (Kotlin + Jetpack Compose + Material 3) do projeto principal **[radar-onibus-avioes-arduino](https://github.com/Magnostico/radar-onibus-avioes-arduino)**, mantendo paridade de algoritmos, telemetria e experiência visual:

| Recurso | Projeto Principal (PC + Arduino Uno) | Esta Extensão Android (`Radar Rio`) |
| :--- | :--- | :--- |
| **Ônibus GTFS-RT (RJ)** | Python + `gtfs-realtime-bindings` + Flask | Decodificador Protobuf nativo em Kotlin ([`GtfsRtDecoder.kt`](app/src/main/java/com/magnostico/radarrio/engine/GtfsRtDecoder.kt)) |
| **Map-Matching 2 Pistas (371)** | `CorridorMap` (`rotas_371.json`) | [`CorridorMap.kt`](app/src/main/java/com/magnostico/radarrio/engine/CorridorMap.kt) com `rotas_371.json` embutido em `assets/` |
| **Alcance Aéreo ADS-B** | `adsb.lol` (100 NM) + `OpenSky` (±1.0° × ±1.2°), raio até **180 km** | [`FlightRadarEngine.kt`](app/src/main/java/com/magnostico/radarrio/engine/FlightRadarEngine.kt) com mesma fusão + enriquecimento `api.adsbdb.com` |
| **Seletor Instantâneo de Modo** | `🚌 Só Ônibus` \| `✈️ Só Aviões` \| `🔀 Ambos` | Barra superior instantânea sincronizada com mapa, cards, anéis e HUD OLED |
| **Alertas Físicos** | Display OLED SSD1306 + LED vermelho + Buzzer | HUD OLED dual-color virtual + Bipes/Sonar nativos + Vibração/Haptics ([`RadarAlertManager.kt`](app/src/main/java/com/magnostico/radarrio/alerts/RadarAlertManager.kt)) |
| **Ponto de Referência** | Coordenada configurável no `config_radar.json` | GPS do celular em 1 toque (**📍 Meu GPS**), toque no mapa (**📌 Mover**) ou padrão Del Castilho |

---

## ✨ Funcionalidades (v1.2.0)

- **Ícone Vetorial de Ônibus + Movimentação Contínua a 60 FPS:**
  - Marcadores vetoriais de ônibus com para-brisa, faróis, retrovisores, seta direcional animada e pulso visual de movimento/alerta — sem depender de fontes emoji nem mostrar apenas números.
  - Interpolação cinemática contínua sincronizada com VSync (**60 FPS**) para ônibus e aeronaves, com rastros aéreos ligados diretamente à cauda do avião.
- **Filtro Anti-Salto e Histerese de Perímetro (Ônibus e Aviões):**
  - **Ônibus (GTFS-RT):** descarte de pacotes fora de ordem (`vTs`), bloqueio de picos impossíveis de GPS, histerese de encaixe na pista (90 m / 135 m), compensação amortecida sem efeito "elástico" ao parar em semáforos e histerese de +85 m na borda do perímetro de alerta.
  - **Aviões (ADS-B):** atualização rápida a cada **3,5 s** no `adsb.lol`, prioridade de fonte (impede o OpenSky de sobrescrever posições mais recentes do `adsb.lol`), fallback `alt_geom`, previsão suave em curvas e histerese de +600 m / +350 m alt no perímetro.
- **Seletor Instantâneo no Topo (`🚌 Só Ônibus` | `✈️ Só Aviões` | `🔀 Ambos`):** alterna em 1 toque os cards de telemetria, camadas do mapa, anéis de alerta, histórico e HUD OLED — com enquadramento automático de câmera.
- **Radar Aéreo Ampliado (até 180 km):**
  - Cobertura de todo o Rio de Janeiro (GIG, SDU, Costa Verde, Serra e Região dos Lagos) fundindo `adsb.lol` (`dist/100`) e `OpenSky Network`.
  - Raio horizontal de alerta configurável de **1,5 km até 50,0 km** (padrão **10,0 km**) e altitude máxima de **1,0 km até 15,0 km** (padrão **12,0 km**).
  - Bússola e ângulo de elevação no céu em tempo real (ex.: `👁 NE 24°`) para localizar o avião olhando pela janela.
- **Motor 1 Hz de Alta Precisão para Ônibus / BRT:**
  - *Polling* condicional via `ETag` e sincronização de relógio com o servidor da Prefeitura do Rio (`dados.mobilidade.rio`).
  - *Map-matching* exato nas duas pistas da Av. Dom Hélder Câmara (`Vindo NS >CTR` e `Indo NS >NS`), ETA e contagem automática de passagens diárias.
  - Suporte a qualquer linha de ônibus ou BRT do Rio.
- **Mapa Interativo Nativo (osmdroid + Canvas 60fps):**
  - 4 estilos de mapa: *Mapa Escuro (Radar)*, *Google Ruas*, *Google Satélite* e *OpenStreetMap*.
  - Pistas desenhadas, marcos `-300m / -600m / -1000m`, sombra do GPS bruto, rastros de voo e bottom sheets detalhados ao tocar em qualquer ônibus ou avião.
- **Interface AMOLED Escura:** otimizada para smartphones Android modernos (testada para Samsung Galaxy S25 FE, Android 8.0+ / API 26–35) com opção de manter tela ligada.

---

## 🏗️ Estrutura do Projeto

```text
app/src/main/
├── assets/
│   └── rotas_371.json              # Geometria das 2 pistas da Av. Dom Hélder Câmara
├── java/com/magnostico/radarrio/
│   ├── MainActivity.kt             # Navegação, barra de modo instantâneo e GPS do aparelho
│   ├── RadarViewModel.kt           # Ciclo de vida do motor 1 Hz via StateFlow
│   ├── data/
│   │   ├── Models.kt               # Modelos de ônibus, voos, OLED e configuração
│   │   └── ConfigStore.kt          # Persistência local (SharedPreferences + histórico/cache JSON)
│   ├── engine/
│   │   ├── GtfsRtDecoder.kt        # Decodificador Protobuf GTFS-RT v2.0 sem dependências externas
│   │   ├── CorridorMap.kt          # Map-matching 2 pistas e projeção longitudinal
│   │   ├── BusRadarEngine.kt       # Motor 1 Hz de ônibus + contagem de passagens
│   │   ├── FlightRadarEngine.kt    # Motor 1 Hz ADS-B 3D (até 180 km) + cache adsbdb
│   │   ├── RadarCoordinator.kt     # Orquestração paralela + arbitragem do HUD OLED
│   │   └── GeoMath.kt              # Haversine, azimute, bússola e projeção
│   ├── alerts/
│   │   └── RadarAlertManager.kt    # Alertas sonoros (bipe / urgente / sonar) e vibração
│   └── ui/
│       ├── theme/Theme.kt          # Paleta escura AMOLED
│       ├── components/
│       │   ├── RadarMapView.kt     # Mapa nativo + Canvas overlay de pistas, anéis e ícones
│       │   └── OledHudCard.kt      # Espelho virtual do display OLED dual-color
│       └── screens/                # Abas Mapa, Ônibus, Aviões e Ajustes/Histórico
```

---

## 🚀 Como Compilar

### Requisitos
- **JDK 17+** (compatível com JDK 21)
- **Android SDK** (`compileSdk 35`, `minSdk 26`)
- **Gradle 8.8+** ou **Android Studio**

### Build e Testes
```bash
# Rodar testes unitários (GeoMath, CorridorMap e GtfsRtDecoder)
gradle testDebugUnitTest

# Compilar APK de release
gradle assembleRelease
```

O APK gerado ficará em `app/build/outputs/apk/release/app-release.apk`.

### Assinatura de Release (Opcional)
Para assinar o APK com sua própria chave (nunca versionada no Git), crie um arquivo local `keystore.properties` na raiz (ignorado pelo `.gitignore`) ou defina as variáveis de ambiente `RADAR_KEYSTORE_FILE`, `RADAR_KEYSTORE_PASS`, `RADAR_KEY_ALIAS` e `RADAR_KEY_PASS`:

```properties
storeFile=keystore/sua-chave.jks
storePassword=SUA_SENHA
keyAlias=radarrio
keyPassword=SUA_SENHA
```

---

## 🔒 Privacidade

- Nenhuma coordenada pessoal é gravada no repositório (o ponto padrão é aproximado em **Del Castilho, RJ**: `-22.881, -43.272`).
- Sua localização GPS (quando você toca em **📍 Meu GPS**) e seu histórico ficam salvos **apenas localmente** no aparelho.
- Todas as APIs consultadas são públicas e gratuitas (`dados.mobilidade.rio`, `api.adsb.lol`, `opensky-network.org` e `api.adsbdb.com`), sem chaves privadas nem telemetria externa.
