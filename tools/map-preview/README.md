# Anteprima della mappa 3D vera

Le schermate dei test (Roborazzi) usano una mappa disegnata: la mappa MapLibre non si può
rendere nei test JVM. Questa pagina riproduce gli strati di `ParkingMap3D.kt` con MapLibre GL JS
sullo stesso stile OpenFreeMap, per vedere palazzi, zone, auto e stallo su dati reali.

```bash
./gradlew :androidApp:testDebugUnitTest --tests '*Car3DRenderTest*'   # esporta le immagini
cd tools/map-preview
cp ../../androidApp/build/outputs/roborazzi/sprites/*.png .
python3 -I make_zones.py ../../shared/src/jvmTest/resources/osm/roma.json
npm i maplibre-gl@4
node shot.js        # parked.png, drive.png, parked-dark.png (serve Playwright + Chromium)
```

Rete necessaria: `tiles.openfreemap.org`. Se cambi gli strati nell'app, aggiorna anche `index.html`.
