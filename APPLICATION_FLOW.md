> **Historical documentation:** This describes the original Apps Script prototype, not the current dedicated-backend version. Start with [README.md](README.md) and [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md).

# 🚀 NotifyTechAI-CallSync: Complete End-to-End Application Flow

**Automatically tracks SIM call duration from Android phones into your CRM via Google Sheets.**

---

## 📊 System Architecture Flow

```
┌─────────────────────────────────────────────────────────────────────┐
│                     COMPLETE APPLICATION FLOW                        │
└─────────────────────────────────────────────────────────────────────┘

1. USER INTERACTION
   └─→ Make a SIM Call (OUTGOING / INCOMING / MISSED)
       └─→ Call ends

2. ANDROID DETECTS CALL END
   └─→ System broadcasts: android.intent.action.PHONE_STATE_CHANGED
       └─→ CallReceiver catches the IDLE state

3. READ CALL LOG
   └─→ CallReceiver queries CallLog.Calls API
   └─→ Extracts: number, duration, call type
   └─→ Formats data into CallRequest object

4. QUEUE BACKGROUND SYNC
   └─→ SyncWorker.enqueue() → WorkManager queue
   └─→ Respects: network constraints + retry policy

5. SEND TO WEBHOOK
   └─→ SyncWorker runs when network available
   └─→ POST JSON to Apps Script webhook
   └─→ Automatic retry (3x) with exponential backoff

6. STORE IN GOOGLE SHEET
   └─→ Apps Script doPost() receives data
   └─→ Parses JSON body
   └─→ Formats duration (seconds → mm:ss)
   └─→ Appends row to Google Sheet

7. CRM ANALYTICS
   └─→ Google Sheet updates in real-time
   └─→ Data ready for analysis, dashboards, leaderboards
```

---

## 🔧 Step-by-Step Component Breakdown

### **STEP 1: User Makes a Call**

When an agent makes or receives a call on their Android phone, the system automatically detects it.

---

### **STEP 2: CallReceiver Detects Call State Changes**

```
State Machine:
  
  RINGING  →  OFF_HOOK  →  IDLE  ← WE ACT HERE
  (incoming)  (answered)  (ended)
```

**File:** `CallReceiver.kt`

**What happens:**
- Tracks previous state (RINGING / OFF_HOOK)
- When state changes to **IDLE** → call has ended
- System has finalized the call log with duration
- Executes: `readLatestCallLog(context)`

**Key Points:**
- Listens for `android.intent.action.PHONE_STATE_CHANGED` broadcast
- Persists state in SharedPreferences (survives app restart)
- 1000ms delay to ensure system finalized the log

**Code Flow:**
```kotlin
// CallReceiver.kt
override fun onReceive(context: Context, intent: Intent) {
    val currentState = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
    
    when (currentState) {
        TelephonyManager.EXTRA_STATE_IDLE -> {
            // Call ended — NOW the call log has the final duration
            val wasOffHook = previousState == TelephonyManager.EXTRA_STATE_OFFHOOK
            
            if (wasOffHook) {
                // Small delay — system takes ~500ms to finalize the log
                CoroutineScope(Dispatchers.IO).launch {
                    kotlinx.coroutines.delay(1000)
                    readLatestCallLog(context)
                }
            }
        }
    }
}
```

---

### **STEP 3: Read Call Log from Android System**

```kotlin
// Query the ContentResolver for CallLog
val cursor = context.contentResolver.query(
    CallLog.Calls.CONTENT_URI,
    projection = [NUMBER, DURATION, TYPE, DATE],
    sortOrder = "DATE DESC"  // Most recent first
)

// Extract latest call:
number   = "+919876543210"
duration = "142"             // seconds
type     = "OUTGOING"        // or INCOMING / MISSED
```

**Extracted Data:**
- **NUMBER**: Phone number dialed or received from
- **DURATION**: Call duration in seconds (as String)
- **TYPE**: OUTGOING / INCOMING / MISSED
- **TIMESTAMP**: ISO format (device time)

**Supported Call Types:**
| Type | Meaning |
|---|---|
| OUTGOING | Call made by agent to customer |
| INCOMING | Call received from customer |
| MISSED | Incoming call not answered |

---

### **STEP 4: Queue Sync Job via WorkManager**

**File:** `SyncWorker.kt`

```kotlin
// Enqueue the sync job
SyncWorker.enqueue(
    context   = context,
    number    = "+919876543210",
    duration  = "142",
    type      = "OUTGOING",
    agent     = Build.MODEL  // e.g., "Pixel 6"
)
```

**Why WorkManager?**
- ✅ Survives process death (OEM phone killers)
- ✅ Automatic retry with exponential backoff (30s → 60s → 120s)
- ✅ Respects network constraints (only syncs when online)
- ✅ Guaranteed execution (even across reboots)

**Retry Policy:**
- Max 3 attempts if network fails
- First retry after 30 seconds
- Exponential backoff: 30s → 60s → 120s
- Gives up after MAX_RETRIES (3)

**WorkManager Configuration:**
```kotlin
val constraints = Constraints.Builder()
    .setRequiredNetworkType(NetworkType.CONNECTED)  // Only sync with internet
    .build()

val request = OneTimeWorkRequestBuilder<SyncWorker>()
    .setInputData(inputData)
    .setConstraints(constraints)
    .setBackoffCriteria(
        BackoffPolicy.EXPONENTIAL,
        30, TimeUnit.SECONDS           // First retry after 30s
    )
    .build()

WorkManager.getInstance(context).enqueue(request)
```

---

### **STEP 5: Prepare JSON Payload**

**File:** `CallRequest.kt` (Data Class)

```kotlin
data class CallRequest(
    @SerializedName("agent")
    val agent: String,

    @SerializedName("number")
    val number: String,

    @SerializedName("duration")
    val duration: String,

    @SerializedName("type")
    val type: String,

    @SerializedName("timestamp")
    val timestamp: String = java.time.Instant.now().toString()
)

// Example Instance:
CallRequest(
    agent     = "Pixel 6",
    number    = "+919876543210",
    duration  = "142",
    type      = "OUTGOING",
    timestamp = "2024-01-15T10:30:00Z"
)

// Converts to JSON:
{
  "agent": "Pixel 6",
  "number": "+919876543210",
  "duration": "142",
  "type": "OUTGOING",
  "timestamp": "2024-01-15T10:30:00Z"
}
```

---

### **STEP 6: Send HTTP POST to Webhook**

**Files:** `RetrofitClient.kt` + `ApiService.kt`

```kotlin
// RetrofitClient.kt - Singleton Configuration
object RetrofitClient {
    private const val WEBHOOK_BASE_URL =
        "https://script.google.com/macros/s/YOUR_DEPLOYMENT_ID_HERE/"
    
    private val okHttpClient: OkHttpClient by lazy {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BODY  // Debug only
        }
        
        OkHttpClient.Builder()
            .addInterceptor(logging)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
    
    val api: ApiService by lazy {
        Retrofit.Builder()
            .baseUrl(WEBHOOK_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
}

// ApiService.kt - Retrofit Interface
interface ApiService {
    @POST("exec")
    suspend fun sendCallData(
        @Body body: CallRequest
    ): retrofit2.Response<Map<String, Any>>
}
```

**HTTP Request Details:**
```
METHOD:  POST
URL:     https://script.google.com/macros/s/{DEPLOYMENT_ID}/exec
Headers: Content-Type: application/json
         User-Agent: Retrofit/2.x OkHttp/x.x

Body:    {
           "agent": "Pixel 6",
           "number": "+919876543210",
           "duration": "142",
           "type": "OUTGOING",
           "timestamp": "2024-01-15T10:30:00Z"
         }

Timeouts:
  - Connect: 30 seconds
  - Read:    30 seconds
  - Write:   30 seconds
```

**Network Flow:**
1. SyncWorker calls `RetrofitClient.api.sendCallData(callRequest)`
2. Retrofit serializes `CallRequest` to JSON using Gson
3. OkHttpClient adds logging interceptor (debug builds only)
4. POST request sent to Apps Script URL
5. Response parsed and returned to SyncWorker

---

### **STEP 7: Apps Script Webhook Receives Data**

**File:** `webhook/Code.gs` (Google Apps Script)

```javascript
/**
 * doPost — receives call data from the Android app.
 *
 * Expected JSON body:
 * {
 *   "agent":     "Pixel 6",
 *   "number":    "+919876543210",
 *   "duration":  "142",           ← seconds
 *   "type":      "OUTGOING",
 *   "timestamp": "2024-01-15T10:30:00Z"
 * }
 */
function doPost(e) {
  try {
    // Parse incoming JSON
    const data = JSON.parse(e.postData.contents);

    // Open Google Sheet
    const sheet = SpreadsheetApp
      .openById(SHEET_ID)
      .getSheetByName(SHEET_NAME);

    // Format duration from seconds to mm:ss
    const secs     = parseInt(data.duration) || 0;
    const mins     = Math.floor(secs / 60);
    const remSecs  = secs % 60;
    const formatted = `${mins}m ${remSecs}s`;

    // Append row to sheet
    sheet.appendRow([
      new Date(),                            // Timestamp (server time)
      data.timestamp || "",                  // Timestamp (device time)
      data.agent     || "Unknown",           // Agent name
      data.number    || "",                  // Phone number
      data.duration  || "0",                 // Duration (raw seconds)
      formatted,                             // Duration (human readable)
      data.type      || "UNKNOWN"            // OUTGOING / INCOMING / MISSED / TEST
    ]);

    return ContentService
      .createTextOutput(JSON.stringify({ success: true }))
      .setMimeType(ContentService.MimeType.JSON);

  } catch (err) {
    return ContentService
      .createTextOutput(JSON.stringify({ success: false, error: err.message }))
      .setMimeType(ContentService.MimeType.JSON);
  }
}

/**
 * doGet — health check endpoint.
 * Visit the URL in a browser to confirm the webhook is live.
 */
function doGet() {
  return ContentService
    .createTextOutput(JSON.stringify({ status: "NotifyTechAI webhook is live ✅" }))
    .setMimeType(ContentService.MimeType.JSON);
}

/**
 * setupSheet — run this ONCE manually to create the header row.
 * Tools → Run → setupSheet
 */
function setupSheet() {
  const ss    = SpreadsheetApp.openById(SHEET_ID);
  let sheet   = ss.getSheetByName(SHEET_NAME);

  if (!sheet) {
    sheet = ss.insertSheet(SHEET_NAME);
  }

  // Only add headers if the sheet is empty
  if (sheet.getLastRow() === 0) {
    sheet.appendRow([
      "Server Time",
      "Device Time",
      "Agent",
      "Phone Number",
      "Duration (s)",
      "Duration",
      "Call Type"
    ]);

    // Style the header row
    sheet.getRange(1, 1, 1, 7)
      .setFontWeight("bold")
      .setBackground("#1A1A2E")
      .setFontColor("#FFFFFF");
  }

  Logger.log("Sheet setup complete.");
}
```

---

### **STEP 8: Data Appears in Google Sheet**

**Final Result in Google Sheets:**

| Server Time | Device Time | Agent | Phone Number | Duration (s) | Duration | Call Type |
|---|---|---|---|---|---|---|
| 1/15/24 10:30:45 | 2024-01-15T10:30:00Z | Pixel 6 | +919876543210 | 142 | 2m 22s | OUTGOING |
| 1/15/24 10:35:12 | 2024-01-15T10:35:00Z | Pixel 6 | +919876543201 | 45 | 45s | INCOMING |
| 1/15/24 11:00:00 | 2024-01-15T11:00:00Z | Pixel 6 | +919876543202 | 0 | 0s | MISSED |
| 1/15/24 11:15:30 | 2024-01-15T11:15:00Z | Pixel 6 | 0000000000 | 0 | 0s | TEST |

---

## 🎯 Key Components Overview

### **1. MainActivity.kt** — User Interface & Permission Handler

**Responsibilities:**
- Shows app status and agent name
- Requests permissions on launch
- Handles permission results
- Starts `CallSyncService` when permissions granted

**UI Elements:**
- `tvAgentName` — Displays device model as agent ID
- `tvWebhookUrl` — Shows webhook URL configuration
- `tvStatus` — Shows current status (green for success, red for error)
- `btnCheckPermissions` — Manually request permissions
- `btnTestSync` — Send test ping to webhook

**Permissions Requested:**
```kotlin
requiredPermissions = listOf(
    Manifest.permission.READ_CALL_LOG,      // Read call history
    Manifest.permission.READ_PHONE_STATE,   // Detect call state
    Manifest.permission.POST_NOTIFICATIONS  // (Android 13+)
)
```

**Key Flow:**
```
onCreate() → checkAndRequestPermissions()
    ↓
if (missing permissions) → permissionLauncher.launch(missing)
    ↓
onPermissionsGranted() → startSyncService()
```

---

### **2. CallReceiver.kt** — Phone State Listener (BroadcastReceiver)

**Responsibilities:**
- Listens for phone state changes
- Tracks call state transitions
- Reads call log when call ends
- Enqueues sync job

**Phone State Transitions:**
```
RINGING (Incoming call starts)
    ↓
OFF_HOOK (Call answered / Outgoing call connects)
    ↓
IDLE (Call ended) ← ACTION TRIGGERED HERE
    ↓
Reset to initial state
```

**SharedPreferences Usage:**
- Persists previous state across app restarts
- Survives system kills
- Key: `prev_state`, `outgoing_number`

**Call Log Query:**
```kotlin
val cursor = context.contentResolver.query(
    CallLog.Calls.CONTENT_URI,
    projection = [NUMBER, DURATION, TYPE, DATE],
    null,
    null,
    "${CallLog.Calls.DATE} DESC"  // Most recent first
)
```

---

### **3. SyncWorker.kt** — Background Sync with Retry (WorkManager)

**Responsibilities:**
- Runs background sync job
- Sends HTTP POST to webhook
- Handles retries automatically
- Respects network constraints

**Execution Flow:**
```
doWork() → Extract input data
    ↓
Create CallRequest object
    ↓
Call RetrofitClient.api.sendCallData()
    ↓
Check response.isSuccessful
    ├─→ YES: Result.success() (DONE)
    └─→ NO: retryOrFail()
            ├─→ runAttemptCount < MAX_RETRIES?
            │   ├─→ YES: Result.retry() (Retry later)
            │   └─→ NO: Result.failure() (Give up)
```

**Input Data Keys:**
```kotlin
KEY_AGENT    = "agent"
KEY_NUMBER   = "number"
KEY_DURATION = "duration"
KEY_TYPE     = "type"
```

**Network Constraints:**
```kotlin
Constraints.Builder()
    .setRequiredNetworkType(NetworkType.CONNECTED)
    .build()
```

---

### **4. RetrofitClient.kt** — HTTP Client Configuration

**Responsibilities:**
- Singleton Retrofit instance
- Configures OkHttpClient
- Sets base URL and timeouts
- Provides API interface

**Configuration Details:**
```kotlin
object RetrofitClient {
    // Must end with trailing slash
    private const val WEBHOOK_BASE_URL = 
        "https://script.google.com/macros/s/YOUR_DEPLOYMENT_ID_HERE/"
    
    // OkHttp logging (debug builds only)
    HttpLoggingInterceptor.Level.BODY
    
    // Timeouts
    connectTimeout: 30 seconds
    readTimeout:    30 seconds
    writeTimeout:   30 seconds
    
    // Converter: Gson for JSON serialization
    GsonConverterFactory.create()
}
```

**⚠️ CRITICAL:** Must be configured with your Apps Script deployment URL before building the app.

---

### **5. CallRequest.kt** — JSON Data Model

**Purpose:**
- Kotlin data class representing call data
- Automatically serialized to JSON by Gson
- Maps to Apps Script webhook expectations

**Fields:**
```kotlin
@SerializedName("agent")
val agent: String

@SerializedName("number")
val number: String

@SerializedName("duration")
val duration: String

@SerializedName("type")
val type: String

@SerializedName("timestamp")
val timestamp: String  // Default: current ISO time
```

**JSON Output Example:**
```json
{
  "agent": "Pixel 6",
  "number": "+919876543210",
  "duration": "142",
  "type": "OUTGOING",
  "timestamp": "2024-01-15T10:30:00Z"
}
```

---

### **6. ApiService.kt** — Retrofit Interface

**Purpose:**
- Defines API endpoints
- Specifies HTTP method and path
- Declares request/response types

**Interface Definition:**
```kotlin
interface ApiService {
    @POST("exec")
    suspend fun sendCallData(
        @Body body: CallRequest
    ): retrofit2.Response<Map<String, Any>>
}
```

**Endpoint Details:**
- **Method:** POST
- **Path:** `exec` (appended to base URL)
- **Full URL:** `https://script.google.com/macros/s/{DEPLOYMENT_ID}/exec`
- **Request Body:** `CallRequest` JSON object
- **Response Type:** `Map<String, Any>` JSON object
- **Async:** `suspend` function (coroutine-based, non-blocking)

---

### **7. Code.gs** — Google Apps Script Webhook

**Purpose:**
- Receives JSON data from Android app
- Parses and validates payload
- Writes data to Google Sheet
- Provides health check endpoint

**Functions:**

**doPost(e) — Main webhook handler**
- Receives POST requests from Android app
- Parses JSON body
- Formats duration (seconds → mm:ss)
- Appends row to Google Sheet
- Returns success/error response

**doGet() — Health check**
- Responds to browser GET requests
- Confirms webhook is live and accessible

**setupSheet() — One-time initialization**
- Creates "Calls" sheet if missing
- Adds header row
- Applies formatting (bold, dark background)
- Run once manually via: Tools → Run → setupSheet

**Important Configuration:**
```javascript
const SHEET_ID   = "YOUR_SHEET_ID";      // Must be set
const SHEET_NAME = "Calls";              // Sheet tab name
```

---

## 🔐 Android Manifest Configuration

**File:** `AndroidManifest.xml`

**Required Permissions:**
```xml
<!-- Read SIM call logs (outgoing, incoming, missed) -->
<uses-permission android:name="android.permission.READ_CALL_LOG" />

<!-- Detect phone state changes (ringing, off-hook, idle) -->
<uses-permission android:name="android.permission.READ_PHONE_STATE" />

<!-- Send call data to Apps Script webhook -->
<uses-permission android:name="android.permission.INTERNET" />

<!-- Keep network alive during sync -->
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

<!-- WorkManager — schedule background sync -->
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />

<!-- Foreground service for reliable background detection -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

**Registered Components:**

| Component | Type | Purpose |
|---|---|---|
| MainActivity | Activity | App launcher, UI, permissions |
| CallReceiver | BroadcastReceiver | Detects phone state changes |
| BootReceiver | BroadcastReceiver | Re-registers after reboot |
| CallSyncService | Service | Foreground service for reliability |

---

## ⚙️ Setup Instructions (Quick Start)

### **1️⃣ Deploy Apps Script Webhook**

1. Go to https://script.google.com
2. Click "New Project"
3. Delete placeholder code and paste `webhook/Code.gs`
4. Replace `YOUR_SHEET_ID` with your Google Sheet ID
5. Click "Deploy" → "New Deployment" → "Web App"
6. Set:
   - **Execute As:** Me (your Google account)
   - **Access:** Anyone
7. Click "Deploy"
8. Copy the deployment URL: `https://script.google.com/macros/s/{DEPLOYMENT_ID}/exec`

### **2️⃣ Configure Android App**

1. Open `RetrofitClient.kt` in Android Studio
2. Find this line:
   ```kotlin
   private const val WEBHOOK_BASE_URL =
       "https://script.google.com/macros/s/YOUR_DEPLOYMENT_ID_HERE/"
   ```
3. Replace `YOUR_DEPLOYMENT_ID_HERE` with your actual DEPLOYMENT_ID from step 1
4. **Important:** Keep the trailing `/` at the end
5. Save the file

### **3️⃣ Set Up Google Sheet**

1. Create a new Google Sheet at https://sheets.google.com
2. Copy the Sheet ID from the URL:
   - URL format: `https://docs.google.com/spreadsheets/d/{SHEET_ID}/edit`
3. In your Apps Script (from Step 1):
   - Replace `YOUR_SHEET_ID` in `Code.gs` with your actual SHEET_ID
4. Run `setupSheet()` function once:
   - Click "Run" next to `setupSheet`
   - Or use: Tools → Run → setupSheet
   - This creates headers and styling

### **4️⃣ Build & Install APK**

```bash
# Using Gradle
./gradlew assembleDebug

# APK location
app/build/outputs/apk/debug/app-debug.apk
```

Or in Android Studio:
- Click "Run" button
- Select your Android device
- App will build and install

### **5️⃣ Test on Device**

1. Launch NotifyTechAI app
2. Tap "Check Permissions" button
3. Grant all requested permissions:
   - ✓ Call Logs
   - ✓ Phone State
   - ✓ Notifications (if Android 13+)
4. Status should show: "✅ Permissions granted — call sync is active"
5. Tap "Send Test Ping" button
6. Open your Google Sheet in browser
7. Within 30 seconds, you should see a TEST row:
   - Agent: Device name
   - Number: 0000000000
   - Type: TEST
   - Duration: 0s

### **6️⃣ Real-world Testing**

1. Make a real outgoing call: Dial any number, wait ~10 seconds, hang up
2. Or receive an incoming call and hang up
3. Check Google Sheet after 30-60 seconds
4. New row should appear with:
   - Your number
   - Actual call duration
   - OUTGOING / INCOMING / MISSED type

---

## 📱 User Journey (Real-world Example)

```
👤 Agent "Rahul" opens NotifyTechAI app on Pixel 6 phone
    ↓
1️⃣ App launches, checks permissions
    ↓
2️⃣ Status shows: "✅ Permissions granted — call sync is active"
    ↓
3️⃣ CallSyncService starts in background
    ↓
4️⃣ Rahul dials client: +919876543210
    ↓
5️⃣ Call is answered and lasts 2 minutes 22 seconds (142 seconds)
    ↓
6️⃣ Rahul hangs up the phone
    ↓
7️⃣ Android system broadcasts IDLE state
    ↓
8️⃣ CallReceiver wakes up and catches IDLE broadcast
    ↓
9️⃣ CallReceiver queries CallLog.Calls ContentProvider
    ↓
🔟 Extracts call data:
    - Number: +919876543210
    - Duration: 142 seconds
    - Type: OUTGOING
    - Timestamp: 2024-01-15T10:30:00Z
    ↓
1️⃣1️⃣ SyncWorker.enqueue() creates WorkRequest
    ↓
1️⃣2️⃣ WorkManager waits for NETWORK_TYPE_CONNECTED
    ↓
1️⃣3️⃣ Phone has WiFi/Data → WorkManager triggers SyncWorker
    ↓
1️⃣4️⃣ SyncWorker.doWork() executes on background thread:
    - Extracts input data
    - Creates CallRequest object:
      {
        "agent": "Pixel 6",
        "number": "+919876543210",
        "duration": "142",
        "type": "OUTGOING",
        "timestamp": "2024-01-15T10:30:00Z"
      }
    ↓
1️⃣5️⃣ RetrofitClient.api.sendCallData() sends HTTP POST:
    - URL: https://script.google.com/macros/s/{ID}/exec
    - Headers: Content-Type: application/json
    - Body: CallRequest JSON
    ↓
1️⃣6️⃣ Apps Script webhook receives POST:
    - Parses JSON body
    - Formats: 142 seconds → "2m 22s"
    ↓
1️⃣7️⃣ Apps Script appends row to Google Sheet:
    | Server Time | Device Time | Agent | Number | Dur(s) | Duration | Type |
    | 1/15/24 10:31 | 2024-01-15T10:30Z | Pixel 6 | +919876543210 | 142 | 2m 22s | OUTGOING |
    ↓
1️⃣8️⃣ Google Sheet updates in real-time
    ↓
1️⃣9️⃣ Rahul opens Google Sheet on laptop
    ↓
2️⃣0️⃣ Sees his call instantly logged
    ↓
2️⃣1️⃣ No manual data entry needed! ✅
```

---

## 🔄 Detailed Data Flow Diagram

```
┌──────────────────────────────────────────────────────────────┐
│                      PHONE USER MAKES CALL                    │
│                  (OUTGOING / INCOMING / MISSED)               │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│           ANDROID SYSTEM: Phone State Broadcasts              │
│                                                               │
│       State Transitions:                                      │
│       RINGING → OFF_HOOK → IDLE                              │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│           CallReceiver.kt: onReceive()                        │
│                                                               │
│   • Receives PHONE_STATE_CHANGED broadcast                   │
│   • Extracts currentState = IDLE                             │
│   • Loads previousState from SharedPreferences               │
│   • Verifies: previousState was OFF_HOOK                     │
│   • Schedules: delay(1000ms) for system to finalize log      │
│   • Calls: readLatestCallLog(context)                        │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│     CallLog.Calls ContentProvider Query (Android System)      │
│                                                               │
│   SELECT NUMBER, DURATION, TYPE, DATE                        │
│   FROM CallLog.Calls                                         │
│   WHERE 1=1                                                  │
│   ORDER BY DATE DESC                                         │
│   LIMIT 1                                                    │
│                                                               │
│   (Gets most recent call entry)                             │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│        Extract Call Data from Cursor:                         │
│                                                               │
│   • number   = "+919876543210"  [String]                     │
│   • duration = "142"             [String, in seconds]        │
│   • typeInt  = 1                 [Int: 1=OUT, 2=INC, 3=MIS] │
│   • date     = 1705312800000     [Long, milliseconds]        │
│                                                               │
│   Convert typeInt to human-readable:                         │
│   • 1 → "OUTGOING"                                           │
│   • 2 → "INCOMING"                                           │
│   • 3 → "MISSED"                                             │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│         SyncWorker.enqueue()                                  │
│                                                               │
│   • Prepare input data:                                      │
│     {                                                        │
│       "agent":    "Pixel 6",                                │
│       "number":   "+919876543210",                          │
│       "duration": "142",                                    │
│       "type":     "OUTGOING"                                │
│     }                                                        │
│                                                               │
│   • Build WorkRequest:                                       │
│     - setInputData(inputData)                               │
│     - setConstraints(NETWORK_CONNECTED)                     │
│     - setBackoffCriteria(EXPONENTIAL, 30s)                 │
│                                                               │
│   • Enqueue to WorkManager:                                 │
│     WorkManager.getInstance(context).enqueue(request)       │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│      WorkManager: Queue & Constraint Checking                 │
│                                                               │
│   1. Store request in WorkManager database                   │
│   2. Check constraint: NetworkType.CONNECTED?                │
│      • If YES → Schedule immediate execution                 │
│      • If NO  → Wait until network available                 │
│   3. Handle retries if previous attempt failed              │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│      SyncWorker.doWork(): Execution on Background Thread      │
│                                                               │
│   1. Extract input data:                                     │
│      agent    = inputData.getString(KEY_AGENT)              │
│      number   = inputData.getString(KEY_NUMBER)             │
│      duration = inputData.getString(KEY_DURATION)           │
│      type     = inputData.getString(KEY_TYPE)               │
│                                                               │
│   2. Create CallRequest object:                             │
│      CallRequest(                                           │
│        agent = "Pixel 6",                                  │
│        number = "+919876543210",                           │
│        duration = "142",                                   │
│        type = "OUTGOING",                                  │
│        timestamp = "2024-01-15T10:30:00Z"                 │
│      )                                                      │
│                                                               │
│   3. Call API:                                              │
│      response = RetrofitClient.api.sendCallData(body)      │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│     RetrofitClient: Build & Send HTTP Request                │
│                                                               │
│   1. OkHttpClient setup:                                    │
│      • Add logging interceptor (debug only)                 │
│      • Set timeouts: 30s connect, 30s read, 30s write     │
│                                                               │
│   2. Gson serialization:                                    │
│      CallRequest object → JSON                             │
│      {                                                      │
│        "agent": "Pixel 6",                                │
│        "number": "+919876543210",                         │
│        "duration": "142",                                │
│        "type": "OUTGOING",                               │
│        "timestamp": "2024-01-15T10:30:00Z"              │
│      }                                                    │
│                                                               │
│   3. Send POST request:                                    │
│      POST /macros/s/{ID}/exec HTTP/1.1                   │
│      Host: script.google.com                             │
│      Content-Type: application/json                      │
│      Content-Length: xyz                                 │
│      User-Agent: Retrofit/2.x OkHttp/x.x                 │
│                                                            │
│      {JSON BODY}                                          │
│                                                               │
│   4. Handle response:                                      │
│      • response.isSuccessful() → 200-299 status           │
│      • response.code() → HTTP status code                 │
│      • response.body() → Response JSON                    │
└──────────────────────────────────────────────────────────────┘
                             ↓
        ┌─────────────────────┴─────────────────────┐
        │                                             │
        ↓                                             ↓
   ✅ SUCCESS (200)                          ❌ FAILURE (4xx/5xx)
   Result.success()                          Result.retry()?
        ↓                                             ↓
    DONE ✓                         ┌─────────────────┴────────────────┐
                                   │                                   │
                           Attempt < MAX_RETRIES?             Attempt >= MAX_RETRIES?
                                   │                                   │
                                   ↓ YES                               ↓ NO
                              Result.retry()                   Result.failure()
                              WorkManager waits:               Give up, log error
                              30s → 60s → 120s
                                   ↓
                           Retry SyncWorker.doWork()
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│   Apps Script Webhook: doPost(e)                             │
│                                                               │
│   1. Receive HTTP POST request                              │
│   2. Parse request body:                                    │
│      const data = JSON.parse(e.postData.contents)         │
│                                                               │
│   3. Extract fields:                                        │
│      agent     = "Pixel 6"                                 │
│      number    = "+919876543210"                           │
│      duration  = "142"                                     │
│      type      = "OUTGOING"                                │
│      timestamp = "2024-01-15T10:30:00Z"                   │
│                                                               │
│   4. Format duration:                                       │
│      secs     = 142                                        │
│      mins     = Math.floor(142 / 60) = 2                 │
│      remSecs  = 142 % 60 = 22                            │
│      formatted = "2m 22s"                                 │
│                                                               │
│   5. Get Google Sheet reference:                           │
│      sheet = SpreadsheetApp                               │
│        .openById(SHEET_ID)                                │
│        .getSheetByName("Calls")                           │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│     Append Row to Google Sheet:                              │
│                                                               │
│   sheet.appendRow([                                         │
│     new Date(),               // Server time: 1/15/24 10:31 │
│     "2024-01-15T10:30:00Z",  // Device time                 │
│     "Pixel 6",                // Agent                       │
│     "+919876543210",          // Phone number                │
│     "142",                    // Duration (seconds)          │
│     "2m 22s",                 // Duration (formatted)        │
│     "OUTGOING"                // Call type                   │
│   ])                                                         │
│                                                               │
│   Row appended to sheet at position N+1                     │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│        Return Success Response:                              │
│                                                               │
│   HTTP/1.1 200 OK                                           │
│   Content-Type: application/json                           │
│                                                               │
│   {                                                         │
│     "success": true                                         │
│   }                                                         │
└──────────────────────────────────────────────────────────────┘
                             ↓
┌──────────────────────────────────────────────────────────────┐
│        Google Sheet Updated                                  │
│   ✅ New row visible in real-time                            │
│   ✅ Ready for analysis & dashboards                        │
│   ✅ CRM data accessible                                    │
│   ✅ No manual entry needed!                                │
└──────────────────────────────────────────────────────────────┘
```

---

## ⚡ Error Handling & Retry Logic

### **Retry Decision Tree**

```
SyncWorker.doWork() executes
    ↓
Try: RetrofitClient.api.sendCallData(body)
    ↓
    ├─→ SUCCESS (Response 200-299)
    │   └─→ Result.success()
    │       └─→ COMPLETE ✅
    │
    ├─→ SERVER ERROR (Response 500+)
    │   └─→ Catch block: Result = retryOrFail()
    │
    ├─→ CLIENT ERROR (Response 4xx except 401)
    │   └─→ Catch block: Result = retryOrFail()
    │
    ├─→ NETWORK ERROR (IOException)
    │   └─→ Catch block: Result = retryOrFail()
    │       └─→ e.message logged
    │
    └─→ retryOrFail():
        ├─→ IF runAttemptCount (0-based) < MAX_RETRIES (3)
        │   ├─→ runAttemptCount = 0 → Attempt 1 → First retry after 30s
        │   ├─→ runAttemptCount = 1 → Attempt 2 → Retry after 60s
        │   ├─→ runAttemptCount = 2 → Attempt 3 → Retry after 120s
        │   └─→ Result.retry() → WorkManager reschedules
        │
        └─→ ELSE (runAttemptCount >= MAX_RETRIES)
            └─→ Result.failure() → Give up, log error
```

### **Exponential Backoff Timeline**

| Attempt | Delay | Total Wait | Status |
|---|---|---|---|
| 1st | Immediate | 0s | First try |
| 2nd | 30s | 30s | Retry after 30 seconds |
| 3rd | 60s | 90s | Retry after 60 seconds |
| 4th | 120s | 210s | Retry after 120 seconds |
| 5th | ❌ | ❌ | FAILED - Give up |

### **Common Error Scenarios**

**Scenario 1: No Internet Connection**
```
SyncWorker enqueued
    ↓
WorkManager checks: NetworkType.CONNECTED?
    ↓
NO → Queue waits
    ↓
User enables WiFi/Data
    ↓
YES → WorkManager triggers SyncWorker
    ↓
Sync succeeds ✅
```

**Scenario 2: Webhook URL Wrong**
```
SyncWorker tries to send POST
    ↓
OkHttpClient fails: 404 NOT FOUND
    ↓
Result.retry() → Wait 30 seconds
    ↓
Retry 1: Still 404
    ↓
Result.retry() → Wait 60 seconds
    ↓
Retry 2: Still 404
    ↓
Result.retry() → Wait 120 seconds
    ↓
Retry 3: Still 404
    ↓
Result.failure() → Give up
    ↓
Fix: Update WEBHOOK_BASE_URL in RetrofitClient.kt
    ↓
Next call will use correct URL ✅
```

**Scenario 3: Sheet ID Wrong**
```
Apps Script receives POST
    ↓
Try: SpreadsheetApp.openById(SHEET_ID)
    ↓
Throws exception: Sheet not found
    ↓
Catch block → return error response
    ↓
Android receives: { success: false, error: "..." }
    ↓
SyncWorker checks: response.isSuccessful()?
    ↓
NO (response code 200 but error in body)
    ↓
Result.retry() → Retry (won't help)
    ↓
Fix: Update SHEET_ID in Code.gs
    ↓
Next sync will work ✅
```

---

## 📱 Phone Manufacturer Compatibility

### **Best Compatibility**

| Phone | Reliability | Notes |
|---|---|---|
| Google Pixel | ✅ Best | Stock Android, no tweaks needed |
| Samsung Galaxy | ✅ Very Good | One UI is close to stock |
| OnePlus | ⚠️ Good | May need battery optimization disabled |

### **Challenging Phones (Chinese OEMs)**

| Phone | Issues | Solution |
|---|---|---|
| Xiaomi | App killed in background | • Settings → Battery → NotifyTechAI → No restrictions<br>• Settings → Apps → NotifyTechAI → Permissions → AutoStart → Enable |
| Realme | Similar to Xiaomi | • Same battery optimization steps<br>• May need to whitelist app from power saver |
| Oppo | Similar to Xiaomi | • Settings → App → Permissions → AutoStart → Enable<br>• Disable battery optimization |

### **Workarounds**

1. **Foreground Service**: App runs with persistent notification
   - User sees "NotifyTechAI is running" notification
   - Prevents OEM from killing the app
   - Implemented via `CallSyncService.kt`

2. **WorkManager**: Guarantees execution
   - Survives process death
   - Retries automatically
   - Respects network constraints

3. **Boot Receiver**: Re-registers after reboot
   - Implemented via `BootReceiver.kt`
   - Automatically restarts service after phone restart

---

## 🔍 Debugging & Troubleshooting

### **Enable Logging**

In `RetrofitClient.kt`:
```kotlin
private val okHttpClient: OkHttpClient by lazy {
    val logging = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG)
            HttpLoggingInterceptor.Level.BODY  // Full request/response logs
        else
            HttpLoggingInterceptor.Level.NONE
    }
    
    OkHttpClient.Builder()
        .addInterceptor(logging)
        .build()
}
```

View logs in Android Studio Logcat:
```
adb logcat | grep "SyncWorker\|CallReceiver\|RetrofitClient"
```

### **Test Webhook Directly**

Open in browser:
```
https://script.google.com/macros/s/{DEPLOYMENT_ID}/exec
```

Expected response:
```json
{
  "status": "NotifyTechAI webhook is live ✅"
}
```

### **Check Google Sheet Logs**

In Apps Script editor:
```
View → Logs
```

Shows execution logs from `setupSheet()` and `doPost()` functions.

### **Common Issues**

**Issue: "Permissions denied"**
- Solution: Tap "Check Permissions" button in app
- Grant: Call Logs, Phone State, Notifications

**Issue: "Call not syncing"**
- Solution: Make a real call, check Google Sheet after 60 seconds
- If still not syncing:
  1. Tap "Send Test Ping" → Check if TEST row appears
  2. If TEST row appears: Webhook works, issue with call detection
  3. If TEST row doesn't appear: Webhook URL is wrong

**Issue: "Webhook 302 redirect"**
- Apps Script may redirect requests
- OkHttp handles POST redirects, but verify:
  ```kotlin
  .followRedirects(true)
  .followSslRedirects(true)
  ```

**Issue: "Android 13+ No notification"**
- Grant `POST_NOTIFICATIONS` permission
- Foreground service notification will appear

---

## 🚀 Future Roadmap

### **Phase 2** — Authentication & Multi-Agent
```
Features:
  ✓ Login system (Google/Email)
  ✓ Multi-agent management
  ✓ Agent-specific dashboards
  ✓ Offline queue (sync when online)
  ✓ Dark mode support
```

### **Phase 3** — Cloud Dashboard
```
Technologies:
  • Next.js frontend
  • PostgreSQL backend
  • Real-time WebSocket updates
  
Features:
  ✓ Live call leaderboard
  ✓ Call duration charts
  ✓ Agent performance analytics
  ✓ Call type distribution
  ✓ Time-based insights
```

### **Phase 4** — AI & Intelligence
```
Features:
  ✓ AI call summarization
  ✓ Voice transcription
  ✓ Real-time call recording
  ✓ Sentiment analysis
  ✓ Predictive insights
```

---

## 📚 Technology Stack

### **Android (Kotlin)**
- **Language:** Kotlin 1.8+
- **Build System:** Gradle
- **Min SDK:** Android 8.0 (API 26)
- **Target SDK:** Android 14 (API 34)

### **Libraries**
| Library | Purpose | Version |
|---|---|---|
| Retrofit | HTTP client | 2.x |
| OkHttp | HTTP engine | 4.x |
| Gson | JSON serialization | 2.8+ |
| WorkManager | Background jobs | 2.8+ |
| AndroidX | Modern Android APIs | Latest |
| Coroutines | Async programming | 1.6+ |

### **Backend**
| Component | Technology |
|---|---|
| Webhook | Google Apps Script |
| Data Storage | Google Sheets |
| API Communication | REST (HTTP POST) |

---

## 📄 License & Attribution

This project is open-source and available on GitHub:
https://github.com/SIDHANTKUMARG/NotifyTechAI-CallSync

---

## 🤝 Support & Contribution

For issues, feature requests, or contributions:
1. Open an issue on GitHub
2. Provide detailed error logs
3. Include device model and Android version
4. Describe steps to reproduce

---

## ✨ Summary

**NotifyTechAI-CallSync delivers:**
- ✅ Automatic call detection (OUTGOING, INCOMING, MISSED)
- ✅ Reliable background sync (WorkManager with 3x retry)
- ✅ Zero manual data entry
- ✅ Real-time CRM updates via Google Sheets
- ✅ Phone manufacturer agnostic (works on all Android phones)
- ✅ Network-aware (respects offline status)
- ✅ Persistent (survives crashes, reboots, OEM killers)
- ✅ Easy setup (5-step configuration)
- ✅ Production-ready (MVP for sales teams)

**This is a complete end-to-end solution for automated sales call tracking! 🎯**


## Attendance (0.5.0 QA)
Admin configures effective-dated company/employee policy → employee Home/Settings opens Attendance → explicit server-acknowledged check-in/out → admin daily/monthly report and separate attendance Excel. Corrections require reason and admin approval; status changes keep history. No policy means no attendance collection. Calls/SIM sharing and attendance are independent. See `docs/ATTENDANCE_0_5.md` for rules and remaining acceptance gates.
