# 倒數計時（Android）V0.9.10

## 📥 下載 APK（測試版）

**[⬇ 下載 Countdown-V0.9.10.apk](https://github.com/meikou1688/countdown-android/raw/main/apk/Countdown-V0.9.10.apk)**　（倒數計時 V0.9.10）

1. 用手機點上面的連結下載
2. 打開檔案安裝；第一次會要求「允許安裝不明來源的應用程式」，請允許瀏覽器或檔案管理員安裝
3. 第一次開始倒數時，請允許「通知」與省電例外，關螢幕也會準時響鈴

- 需要 Android 7.0 以上；華為 HarmonyOS NEXT 不支援 APK
- 簽章 SHA-256：`80dc85326c9f51d6a53c5015449aeecb9eae13a52893395ef0de10dc204f50b1`
- APK SHA-256：`ec0ac64c491045925cbd9f2eb3d892e7aa3e7553a9664e232eb8707fbf366d5a`


全螢幕黑底倒數計時器，直式橫式都能用，數字使用 Anton 窄體粗黑字（垂直拉長 30%），清楚易讀。

## V0.9～V0.9.10 新增

- **螢幕關閉也照常倒數與響鈴**：倒數時間表交給 Android 前景服務（TimerService）＋喚醒鎖，並以系統鬧鐘（AlarmClock）備援，手機深度休眠也會準時響。通知列顯示剩餘時間；時間到可直接在通知按「停止響鈴」，並會顯示在鎖定畫面上。
- **只有按鈕能開始倒數**：開啟 App、重置後、暫停後點螢幕都不會開始；只有「開始倒數」「開始」「繼續」按鈕。
- **鈴聲**：使用自訂鈴聲樣本（assets/bell.pcm），前一聲敲完後隔 0.1 秒就響下一聲（每聲起點相距 0.32 秒），餘音不剪掉、自然延續到下一聲底下，最後一聲完整響完；「短響＋長響」的短聲與長聲之間隔 0.4 秒，聽得出是兩段；長響每 0.2 秒再敲一次形成連續鈴聲。響度提升 10 dB（預看限幅器，不破音），播放時再加系統響度增強 +4 dB。鈴聲重疊時不會互相切掉。
- **關於APP（V0.9.10）**：設定畫面最下面的「關於APP」可查看目前版本與歷次改版歷程。
- **平板字體放大（V0.9.9）**：平板上的時間轉盤（總時間與各區段）、分秒標示與快速選擇按鈕加大，手機畫面不變。
- **支援 Android 16（V0.9.8）**：目標版本升級為 Android 16（API 36），符合 Google Play 上架規定。
- **新 LOGO（V0.9.7）**：黃底放射光芒、黑色斜帶上黃色大字「倒數／計時」，人物只露出頭。
- 第一次開始倒數時，會詢問「通知權限」與「不要因省電暫停」，請都按允許。

## 功能

- **滾輪設定時間**：分、秒兩個滾輪各自獨立調整，最長 99:59，附快速選擇
- **區段**：最多 8 個，每個區段都可以單獨設定：
  - 觸發時間：螢幕倒數到幾分幾秒時觸發（卡片上同時顯示「開始後經過多久」）
  - 文字顏色：白、黃、橙、亮紅、粉、紫、藍、青、綠
  - 鈴聲：無聲／短響一聲／短響兩聲／短響三聲／短響＋長響 1.5 秒／長響 3 秒
  - 區段內重複：每 5～120 秒再響一次
- **時間到**：可選鈴聲或無聲，數字閃 3 秒；有鈴聲時可選擇持續響到點螢幕（最長 3 分鐘）
- **時間軸預覽**：一眼看出整段倒數的顏色分佈
- 按「開始倒數」後畫面只剩數字；點螢幕＝暫停並出現「繼續／重置／返回設定」
- 「重置」回到原本設定的總時間並停住，按「開始」或點螢幕重新倒數
- 返回鍵：倒數中→暫停、響鈴中→停止、暫停或重置後→回設定

範例：總時間 12:00，在 11:00 設一個區段（黃、短響一聲），在 09:00 設一個區段（亮紅、短響三聲），時間到選「長響 3 秒」。

## 相容性

| 項目 | 設定 |
|---|---|
| 最低版本 | **Android 7.0**（API 24） |
| 目標版本 | Android 16（API 36） |
| CPU 架構 | 不含原生程式碼，ARM／ARM64／x86 全部適用，也相容 16KB 記憶體分頁的新機 |
| 簽章 | v1 + v2 + v3 全開 |
| 品牌 | Samsung、Google Pixel、小米／紅米／POCO、OPPO、realme、vivo、ASUS、Sony、Motorola、Nothing、Sharp 等 Android 手機皆可安裝；華為／榮耀若是 EMUI 或 HarmonyOS 2–4 可安裝，**HarmonyOS NEXT（5.0 以後）不支援 APK** |

## 建置 APK

需要搭配另外提供的「countdown-signing」簽章資料夾（裡面有詳細說明）。

### Android Studio
1. 把 `countdown-release.jks`、`keystore.properties` 放到這個資料夾最上層
2. File → Open 開啟這個資料夾，等 Gradle 同步完成
3. Build → Generate App Bundles or APKs → Build APK(s)（或 `gradlew assembleRelease`）
4. APK：`app/build/outputs/apk/release/app-release.apk`

### GitHub Actions
1. 建立 **Private** repo，依 `GitHub-Secrets.txt` 新增 4 個 Secrets
2. 上傳這個資料夾的全部內容（包含 `.github`、`gradle`、`gradlew`）
3. Actions 跑完後下載 **countdown-apk**

## 安裝到手機

1. 把 APK 傳到手機，點開安裝，依提示允許「安裝不明來源的應用程式」
2. 出現 Google Play 安全防護「未知的開發人員」提示時，選「仍要安裝」
3. 小米／OPPO／vivo 的安全掃描提示同樣選繼續安裝

## 使用提醒

- 鈴聲走「**鬧鐘音量**」，就算媒體音量轉小或開靜音模式也會響；在 App 內按音量鍵就是調整鬧鐘音量
- 倒數時 App 會讓螢幕保持常亮；切到別的 App 或鎖定螢幕時，系統可能暫停計時聲音
- 小米、OPPO、vivo 等省電較積極的手機，倒數時請保持在 App 畫面

## 檔案結構

- `app/src/main/assets/index.html`：畫面、滾輪、計時邏輯
- `app/src/main/java/.../MainActivity.java`：全螢幕、返回鍵、瀏海安全距離、WebView 當機自動復原
- `app/src/main/java/.../Bell.java`：鈴聲合成與鬧鐘通道播放、震動、滾輪觸感
- `app/src/main/assets/licenses/`：Anton 字型授權（SIL OFL 1.1，可免費商用）
