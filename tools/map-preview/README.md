# Anteprima della mappa 3D vera

Le schermate dei test (Roborazzi) usano una mappa disegnata: la mappa MapLibre non si può
rendere nei test JVM. Questa pagina riproduce gli strati di `ParkingMap3D.kt` con MapLibre GL JS
sullo stesso stile OpenFreeMap, per vedere palazzi, zone, auto e stallo su dati reali.

```bash
./gradlew :androidApp:testDebugUnitTest --tests '*Car3DRenderTest*'   # esporta le immagini
cd tools/map-preview
cp ../../androidApp/build/outputs/roborazzi/sprites/*.png .
../../gradlew -p ../.. :shared:jvmTest --tests '*MapPreviewExport*'   # zone dal codice dell'app
cp ../../shared/build/map-preview/*.geojson .
npm i maplibre-gl@4
node shot.js        # parked.png, drive.png, parked-dark.png, street.png (serve Playwright + Chromium)
node video.js       # fotogrammi in frames/: volo dalla posizione all'auto nello stallo
ffmpeg -framerate 30 -i frames/%04d.png -c:v libx264 -pix_fmt yuv420p -crf 20 video.mp4
```

Rete necessaria: `tiles.openfreemap.org`. Se cambi gli strati nell'app, aggiorna anche `index.html`.
