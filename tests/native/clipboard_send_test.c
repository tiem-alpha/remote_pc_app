/* Exercise the actual Android clipboard/event code with a simulated RDP peer.
 * No desktop connection is needed. Run inside ART for WinPR's Unicode conversion. */
#include <assert.h>
#include <stdio.h>
#include <stdarg.h>
#include "android_cliprdr.c"
#undef TAG
static int received;
static BOOL record_key(rdpInput* input, UINT16 flags, UINT16 code)
{
    assert(code == received);
    assert(flags == (received % 2 ? KBD_FLAGS_RELEASE : 0));
    received++;
    return TRUE;
}
#define freerdp_input_send_keyboard_event record_key
#include "android_event.c"

static JNIEnv* test_env;
static int remote_copies;
static int list_responses;

jboolean jni_attach_thread(JNIEnv** env)
{
    *env = test_env;
    return JNI_FALSE;
}

void jni_detach_thread(void) { assert(0); }

static UINT confirm_list(CliprdrClientContext* context, const CLIPRDR_FORMAT_LIST_RESPONSE* response)
{
    assert(response->common.msgType == CB_FORMAT_LIST_RESPONSE);
    assert(response->common.msgFlags == CB_RESPONSE_OK);
    list_responses++;
    return CHANNEL_RC_OK;
}

static UINT request_text(CliprdrClientContext* context, const CLIPRDR_FORMAT_DATA_REQUEST* request)
{
    assert(list_responses == 2);
    assert(request->requestedFormatId == CF_UNICODETEXT);
    return CHANNEL_RC_OK;
}

static int callback_count;
static jlong last_request;
static int last_accepted;

void freerdp_callback(const char* name, const char* signature, ...)
{
    if (strcmp(name, "OnRemoteClipboardChanged") == 0)
    {
        va_list values;
        va_start(values, signature);
        assert(va_arg(values, jlong) != 0);
        jstring text = va_arg(values, jstring);
        va_end(values);
        const jchar expected[] = { 'V', 'i', 0x1EC7, 't', ' ', 0xD83D, 0xDE00, 10, '2' };
        assert((*test_env)->GetStringLength(test_env, text) == 9);
        jchar actual[9];
        (*test_env)->GetStringRegion(test_env, text, 0, 9, actual);
        assert(memcmp(actual, expected, sizeof(expected)) == 0);
        remote_copies++;
        return;
    }
    assert(strcmp(name, "OnClipboardSendResult") == 0);
    assert(strcmp(signature, "(JJZ)V") == 0);
    va_list args;
    va_start(args, signature);
    assert(va_arg(args, jlong) != 0);
    last_request = va_arg(args, jlong);
    last_accepted = va_arg(args, int);
    va_end(args);
    callback_count++;
}

static UINT accept_format_list(CliprdrClientContext* context, const CLIPRDR_FORMAT_LIST* list)
{
    assert(list->numFormats > 0);
    return CHANNEL_RC_OK;
}

static void send_text(freerdp* instance, const char* text, UINT64 request)
{
    androidContext* afc = (androidContext*)instance->context;
    ANDROID_EVENT_CLIPBOARD* event = android_event_clipboard_new(text, strlen(text), "text/plain");
    assert(event);
    event->requestId = request;
    assert(android_push_event(instance, (ANDROID_EVENT*)event));
    assert(android_process_event(afc->event_queue, instance));
}

static void ack(CliprdrClientContext* context, BOOL accepted)
{
    CLIPRDR_FORMAT_LIST_RESPONSE response = {0};
    response.common.msgFlags = accepted ? CB_RESPONSE_OK : CB_RESPONSE_FAIL;
    assert(android_cliprdr_server_format_list_response(context, &response) == CHANNEL_RC_OK);
}

#define KEY_COUNT 20000
static void* queue_keys(void* arg)
{
    freerdp* instance = arg;
    for (int i = 0; i < KEY_COUNT; i++)
    {
        ANDROID_EVENT_KEY* key = android_event_key_new(i % 2 ? KBD_FLAGS_RELEASE : 0, i);
        assert(key && android_push_event(instance, (ANDROID_EVENT*)key));
    }
    return NULL;
}

static void test_fast_typing(freerdp* instance, ANDROID_EVENT_QUEUE* queue)
{
    pthread_t producer;
    assert(pthread_create(&producer, NULL, queue_keys, instance) == 0);
    while (received < KEY_COUNT)
    {
        assert(WaitForSingleObject(queue->isSet, 5000) == WAIT_OBJECT_0);
        int before = received;
        assert(android_check_handle(instance));
        assert(received - before <= 64);
    }
    assert(pthread_join(producer, NULL) == 0);
    assert(received == KEY_COUNT);
}

JNIEXPORT jint JNICALL Java_ClipboardProtocolTest_runTests(JNIEnv* env, jclass cls)
{
    test_env = env;
    freerdp instance = {0};
    androidContext afc = {0};
    CliprdrClientContext cliprdr = {0};
    instance.context = &afc.common.context;
    afc.common.context.instance = &instance;
    afc.clipboard = ClipboardCreate();
    assert(afc.clipboard);
    afc.cliprdr = &cliprdr;
    afc.clipboardSync = TRUE;
    cliprdr.custom = &afc;
    cliprdr.ClientFormatListResponse = confirm_list;
    cliprdr.ClientFormatDataRequest = request_text;
    cliprdr.ClientFormatList = accept_format_list;
    assert(android_event_queue_init(&instance));

    test_fast_typing(&instance, afc.event_queue);
    send_text(&instance, "old clipboard", 0);
    // Force cached Unicode conversion of the old clipboard before replacing it.
    UINT32 size = 0;
    void* old = ClipboardGetData(afc.clipboard, CF_UNICODETEXT, &size);
    assert(old);
    free(old);
    send_text(&instance, "Tiếng Việt 😀\n  dòng 2", 101);
    assert(callback_count == 0);
    ack(&cliprdr, TRUE); // ACK for ordinary clipboard sync must not trigger paste.
    assert(callback_count == 0);
    ack(&cliprdr, TRUE);
    assert(callback_count == 1 && last_request == 101 && last_accepted);
    UINT32 format = ClipboardRegisterFormat(afc.clipboard, "text/plain");
    char* text = ClipboardGetData(afc.clipboard, format, &size);
    assert(text && strcmp(text, "Tiếng Việt 😀\n  dòng 2") == 0);
    free(text);
    const UINT16 expected[] = { 'T','i',0x1EBF,'n','g',' ','V','i',0x1EC7,'t',' ',
                               0xD83D,0xDE00,13,10,' ',' ','d',0xF2,'n','g',' ','2',0 };
    UINT16* unicode = ClipboardGetData(afc.clipboard, CF_UNICODETEXT, &size);
    assert(unicode && size == sizeof(expected));
    assert(memcmp(unicode, expected, size) == 0);
    free(unicode);

    send_text(&instance, "pending", 102);
    send_text(&instance, "another local copy", 0);
    assert(callback_count == 2 && last_request == 102 && !last_accepted);
    ack(&cliprdr, TRUE);
    ack(&cliprdr, TRUE);
    assert(callback_count == 2);

    send_text(&instance, "rejected", 103);
    ack(&cliprdr, FALSE);
    assert(callback_count == 3 && last_request == 103 && !last_accepted);

    send_text(&instance, "remote copy wins", 104);
    CLIPRDR_FORMAT_LIST remote_list = {0};
    assert(android_cliprdr_server_format_list(&cliprdr, &remote_list) == CHANNEL_RC_OK);
    assert(callback_count == 4 && last_request == 104 && !last_accepted);
    ack(&cliprdr, TRUE);
    assert(callback_count == 4);

    afc.clipboardSync = FALSE;
    send_text(&instance, "clipboard disabled", 105);
    assert(callback_count == 5 && last_request == 105 && !last_accepted);
    afc.clipboardSync = TRUE;
    send_text(&instance, "channel still works", 106);
    ack(&cliprdr, TRUE);
    assert(callback_count == 6 && last_request == 106 && last_accepted);

    afc.clipboardRequestEvent = CreateEvent(NULL, TRUE, FALSE, NULL);
    assert(afc.clipboardRequestEvent);
    CLIPRDR_FORMAT formats[] = { { CF_TEXT, NULL }, { CF_UNICODETEXT, NULL } };
    remote_list.numFormats = 2;
    remote_list.formats = formats;
    assert(android_cliprdr_server_format_list(&cliprdr, &remote_list) == CHANNEL_RC_OK);
    const UINT16 copied[] = { 'V', 'i', 0x1EC7, 't', ' ', 0xD83D, 0xDE00, 13, 10, '2', 0 };
    CLIPRDR_FORMAT_DATA_RESPONSE data = {0};
    data.common.msgFlags = CB_RESPONSE_OK;
    data.common.dataLen = sizeof(copied);
    data.requestedFormatData = (const BYTE*)copied;
    assert(android_cliprdr_server_format_data_response(&cliprdr, &data) == CHANNEL_RC_OK);
    assert(remote_copies == 1);
    free(afc.serverFormats);
    CloseHandle(afc.clipboardRequestEvent);
    android_event_queue_uninit(&instance);
    ClipboardDestroy(afc.clipboard);
    puts("PASS: 20000 concurrent key events, ACK ordering, UTF-8/UTF-16 Vietnamese + emoji, stale conversion, replacement, rejection, disabled channel");
    return 0;
}
