# Trouve AirPods

<img src="art/preview-round.png" width="96" align="right" alt="Icône">

Petite appli Android pour retrouver des AirPods égarés dans la maison, au « chaud / froid », grâce au signal Bluetooth qu'ils émettent en continu.

- Écoute les annonces Bluetooth Apple (fabricant `0x004C`, message `0x07` « proximity pairing ») des AirPods et Beats.
- Radar animé : les ondes accélèrent et passent du bleu au rouge quand on approche ; bip de plus en plus rapide, vibration à moins d'un mètre.
- Près de leur iPhone : modèle et batteries (écouteurs, boîtier). Loin de leur iPhone : annonce chiffrée, seul le signal compte.
- L'adresse Bluetooth des AirPods change toutes les ~15 min : l'appli suit le signal le plus fort, ou l'appareil touché dans la liste.

Limite : un écouteur hors de son boîtier avec la batterie vide n'émet plus rien.

## Installer

Télécharger `trouve-airpods.apk` dans les [Releases](../../releases) (Android 8 minimum). Autoriser la localisation : Android l'exige pour scanner le Bluetooth.

## Compiler

Sans Gradle, avec le SDK Android (`platforms;android-30`, `build-tools;35.0.0`) et un JDK :

```sh
./build.sh   # produit trouve-airpods.apk et l'installe si un téléphone est branché (adb)
```
