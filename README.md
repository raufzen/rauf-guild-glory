# RAUF GUILD GLORY (Android)

Branded, **self-contained** Android app for the Guild Glory Control Panel by **RAUFZEN**.

Termux-jaisa simple: app kholo → panel phone ke andar hi automatic start ho jaata hai →
WebView me panel khul jaata hai. Koi URL dalne ki zaroorat nahi.

- Python 3.10 runtime + panel code APK ke andar bundled (Chaquopy)
- Panel `127.0.0.1` par chalta hai (bahar se accessible nahi)
- Data app ke private storage me save hota hai (accounts, teams, users)
- Dark-green branded splash, icon, banner
- Pull-to-refresh, file upload, downloads, back navigation
- Agar panel start na ho: error screen par log + Retry button

## Build

APK GitHub Actions se automatically build hota hai (`main` branch push par).
Releases page se download karo.

## Notes

- App sirf apne accounts/systems par use karo.
- Panel ka data phone ke app storage me rehta hai; uninstall karne par delete ho jaata hai.

Developed by RAUFZEN — https://raufzen.github.io
