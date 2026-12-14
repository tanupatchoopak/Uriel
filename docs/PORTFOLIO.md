# Uriel — ผู้ช่วยสั่งงานด้วยเสียงภาษาไทย ที่ทำงานในเครื่องทั้งหมด

> **ฉบับย่อ:** แอป Android สั่งงานด้วยเสียงภาษาไทย ทำงานออฟไลน์ทั้งหมด ทั้งคำปลุก
> การฟังคำสั่ง และโมเดล AI (Gemma 4 E2B) บนเครื่อง เปิดแอป เล่นเพลงใน Spotify
> ตั้งปลุกด้วยการบอกเวลาแบบไทย นำทาง และเตรียมโทรหรือส่งข้อความให้ผู้ใช้กดยืนยันเอง
> โดยแอปไม่ขอสิทธิ์โทรออกหรือส่ง SMS เลย — Kotlin, Jetpack Compose, LiteRT-LM, Vosk, 141 unit tests
>
> **Short:** An offline Thai voice assistant for Android. Wake word, speech recognition and
> an on-device LLM (Gemma 4 E2B) all run on the phone. It opens apps, plays Spotify, sets
> alarms from spoken Thai times, and prepares calls and messages for the user to confirm —
> without ever holding call or SMS permissions. Kotlin · Jetpack Compose · LiteRT-LM · Vosk.

แอป Android ที่สั่งงานโทรศัพท์ด้วยเสียงภาษาไทยได้โดยไม่ต้องส่งเสียงหรือข้อความออกไปเซิร์ฟเวอร์ คำปลุก การฟังคำสั่ง การตีความด้วยโมเดล AI และเสียงตอบกลับ รันอยู่บนเครื่องทั้งหมด ใช้งานได้แม้เปิดโหมดเครื่องบิน

## ทำอะไรได้

พูดว่า **"Hey Uriel"** หรือแตะปุ่มลอยสีทอง แล้วพูดคำสั่งเป็นภาษาไทยธรรมดา

- **เปิดแอป** — "เปิด YouTube", "เปิดไลน์"
- **เพลง** — "เปิดเพลงแสงสุดท้าย", "เปิดเพลงที่ถูกใจ" เล่นใน Spotify ให้ทันทีผ่าน Spotify Web API
- **โทรออก** — "โทรหาแม่" เปิดหน้าโทรพร้อมเบอร์ ผู้ใช้กดโทรเอง
- **ส่งข้อความและไลน์** — "ส่งข้อความหาแม่ว่าเดี๋ยวถึง" พิมพ์ไว้ให้ ผู้ใช้กดส่งเอง
- **ตั้งปลุก** — "ตั้งปลุก 6 โมงครึ่ง", "ตั้งปลุกตี 5" เข้าใจการบอกเวลาแบบไทย
- **นำทาง / ค้นหา / หน้าตั้งค่าเครื่อง** — "นำทางไปสยามพารากอน", "เปิดไวไฟ"
- **ถามตอบสั้นๆ** — โมเดลตอบกลับเป็นเสียงและแสดงข้อความบนจอ

## จุดเด่นทางเทคนิค

- **โมเดลภาษาในเครื่อง** — Gemma 4 E2B (2.6 GB) ผ่าน LiteRT-LM แปลงคำพูดเป็นคำสั่งตามโปรโตคอล 8 แบบที่ออกแบบเอง ตอบในเครื่องภายใน 0.6–2.2 วินาที
- **ระบบตีความหลายชั้น** — ตัวจับเวลาปลุก → โมเดล AI → ตัวจับคำสำคัญ → กฎพื้นฐาน ถ้าโมเดลไม่อยู่หรือช้า แอปยังทำงานต่อได้ด้วยชั้นล่าง
- **คำปลุกแบบออฟไลน์** — Vosk จำกัดไวยากรณ์ พร้อมเกณฑ์ความมั่นใจที่ปรับจากค่าที่วัดจริง (เสียงรอบข้าง ~0.61 เสียงพูดจริง 0.89–1.00)
- **ตั้งปลุกด้วยภาษาไทย** — ตัวแปลงเวลาที่เข้าใจ ตี / โมงเช้า / บ่าย / โมงเย็น / ทุ่ม / เที่ยงคืน และแปลงกลับเป็นคำพูดตอนยืนยัน ทดสอบไป-กลับครบทุกชั่วโมง
- **จับคู่ชื่อข้ามภาษา** — พูดชื่อเป็นภาษาไทยก็หารายชื่อที่บันทึกเป็นภาษาอังกฤษเจอ ("วัญชลี" ↔ "Wanchalee") ด้วยการเทียบเสียงอ่าน
- **เสียงพูดที่ชัดขึ้น** — เลือกเสียงไทยคุณภาพสูงสุดที่ใช้ออฟไลน์ได้ให้อัตโนมัติ แปลงชื่อแอปเป็นคำอ่านไทย และอ่านชื่อเพลงภาษาอังกฤษด้วยเสียงอังกฤษ
- **Spotify Web API** — ล็อกอินแบบ OAuth PKCE (ไม่มี client secret ในแอป) เล่นเพลง เพลย์ลิสต์ และเพลงที่ถูกใจ ถ้าออฟไลน์จะเปิดหน้าเพลงให้แทน

## ออกแบบโดยคำนึงถึงความปลอดภัย

- **เตรียมให้ ไม่ทำแทน** — แอปไม่ขอสิทธิ์โทรออก (`CALL_PHONE`) หรือส่ง SMS (`SEND_SMS`) เลย ทุกการโทรหรือส่งข้อความจะเปิดหน้าจอให้ผู้ใช้ยืนยันเอง ถ้าฟังผิดหรือจับชื่อผิดจึงไม่เสียหายอะไร
- **คำยืนยันพูดตรงตามจริง** — ตอบว่า "เตรียมไว้ให้แล้ว" ไม่ใช่ "ทำแล้ว" เพราะผู้ใช้มักไม่ได้มองจอ
- **ข้อมูลส่วนตัวไม่หลุด** — log ที่มีเนื้อหาคำสั่งถูกตัดออกจาก release build (ตรวจจาก DEX แล้ว) เบอร์โทรใน log แสดงแค่ 4 หลักท้าย

## เทคโนโลยี

Kotlin · Jetpack Compose (Material 3) · LiteRT-LM (Gemma 4 E2B) · Vosk · Android SpeechRecognizer / TextToSpeech · Spotify Web API (OAuth PKCE) · JUnit

ประมาณ 7,500 บรรทัด Kotlin · unit tests 141 ข้อ · ชุดประเมินโมเดลผ่าน 10/10 (คำสั่งเดิม) และ 23/23 (คำสั่งใหม่)

## ภาพหน้าจอ

| | |
|---|---|
| `screenshots/01-home.png` | หน้าแรก: สถานะพร้อมใช้งานและปุ่มเริ่ม |
| `screenshots/02-setup-steps.png` | ขั้นตอนตั้งค่า แยกส่วนที่จำเป็นกับส่วนเสริม |
| `screenshots/03-help.png` | หน้า "Uriel ทำอะไรได้บ้าง" พร้อมตัวอย่างคำสั่ง |
| `screenshots/04-help-safety.png` | สิ่งที่ Uriel ไม่ทำแทนผู้ใช้ |
| `screenshots/05-settings-voice.png` | ตั้งค่าเสียง: ความเร็ว ระดับเสียง เลือกเอนจินและเสียง |
| `screenshots/06-command-panel.png` | หน้าต่างคำสั่งลอย แสดงคำตอบจากโมเดลในเครื่อง |

---

## English summary

**Uriel** is an offline-first Thai voice assistant for Android. Wake word, speech
recognition, an on-device language model (Gemma 4 E2B via LiteRT-LM) and speech output
all run on the phone, so it keeps working in airplane mode. It opens apps, plays music
through the Spotify Web API, sets alarms from spoken Thai times, navigates, searches, and
prepares calls and messages. The app holds no `CALL_PHONE` or `SEND_SMS` permission:
every call and message is set up on screen for the user to confirm, so a misheard command
costs nothing. Built in Kotlin and Jetpack Compose, with 141 unit tests.
