# Connecting AURORA to Gmail (read-only)

About 15 minutes, once, free. You create a small "project" in your own Google account that lets
AURORA ask for permission to read your mail. AURORA never sees your Google password: you sign in on
Google's own page, and you can revoke AURORA's access at any time.

## 1. Create the project (in your browser)

1. Go to **console.cloud.google.com** and sign in with the Gmail account AURORA should read.
   Accept Google Cloud's terms if it asks (that's your decision; it's free for this use).
2. Top bar → project picker → **New project** → name it `AURORA` → **Create**, then select it.

## 2. Switch on the Gmail API

3. Menu → **APIs & Services → Library** → search **Gmail API** → **Enable**.

## 3. The consent screen (what Google shows you when AURORA asks)

4. Menu → **Google Auth Platform** (or **APIs & Services → OAuth consent screen**) → **Get started**.
5. **App name** `AURORA`, **user support email**: your address → Next.
6. **Audience: External** → Next. **Contact email**: your address → Next → agree → **Create**.
7. **Audience** → **Test users** → **Add users** → your Gmail address → Save.
8. **Data access** → **Add or remove scopes** → tick
   `https://www.googleapis.com/auth/gmail.readonly` (read all your mail, no changes, no sending) →
   Update → Save.

## 4. The "Desktop app" client

9. **Clients** (or **Credentials**) → **Create client** → **Application type: Desktop app** → name
   `AURORA desktop` → **Create**.
10. **Download JSON**. Leave it in your Downloads folder and tell me; I'll move it to
    `I:\Aurora\Data\google_oauth_client.json` (the Data folder never goes into git). Don't paste its
    contents into the chat.

## 5. Connect

11. AURORA → **Settings → Gmail → Connect Gmail…** → your browser opens Google's sign-in → choose
    your account. While the project is in Testing, Google warns "Google hasn't verified this app":
    that's expected for your own project → **Continue** → allow **read your email** → "AURORA is
    connected to Gmail." Close the tab.
12. In Chat: "check my Gmail".

## Replies (optional)

AURORA can send replies you approve, one yes per email. To allow it:

1. Google Cloud → **Google Auth Platform → Data access → Add or remove scopes** → also tick
   `https://www.googleapis.com/auth/gmail.send` (send email on your behalf) → Update → Save.
2. AURORA → **Settings → Gmail → Allow replies…** → approve in the browser (Google lists reading
   and sending).
3. In Chat: "check my Gmail", then "reply to email 1 saying I'll be there". AURORA shows the
   recipient, subject and the whole text, and sends only when you answer **yes** (or "yes, send
   it"). Anything else sends nothing; "change the reply to: …" makes a new draft that needs a new
   yes. No attachments. Every draft, approval and send is listed in `Data\email_audit.jsonl`
   (who, when, Gmail's id; never the text).
4. Optional signature: in `aurora/config/local_settings.py`, `GMAIL_SIGNATURE = "Best regards,\nYour name"`.

To stop sending: Settings → Gmail → Disconnect, then Connect again (read-only), or remove the
`"GmailReply"` line from PERMISSION_GRANTS.

## End-of-day report

Settings → Gmail → tick **End-of-day email report at**, choose the time and where it's announced
(this PC, your phone, or both). For the phone, also tick **Email report** for your phone on the
Phone page. AURORA must be running at that time (the notification area is enough); if the PC was
asleep, the report is made when it's back that day. Ask "email report" in Chat to read it.

## Good to know

- **The 7-day sign-in limit**: while the Google project is in Testing, Google ends the sign-in every
  7 days. To stop that, publish the project ("In production"):
  - Google first wants a public home page and privacy policy on a domain listed under **Branding →
    Authorized domains**. AURORA's are two small pages on GitHub Pages
    (`harshadm815.github.io/aurora-assistant`, public repository `aurora-assistant`; the AURORA code
    stays private).
  - Don't upload a logo: that makes Google require verification.
  - Then press **Audience → Publish app → Confirm**.
  - Then sign in again once in AURORA (Settings → Gmail → **Allow replies…**, or **Connect** for
    read-only). The sign-in made while in Testing keeps its 7-day end.
  - For your own personal use, Google doesn't require verification or a security assessment.
    Sign-in keeps showing the "unverified app" warning, and at most 100 Google accounts could ever
    use it.
  - Done on 2026-11-20.
- **Disconnect**: Settings → Gmail → Disconnect (asks Google to revoke access and deletes the sign-in
  from this PC), or at myaccount.google.com → Security → Third-party access.
- **Internet setting**: AURORA's internet access applies (Settings → Internet and network). In "ask"
  mode, the first Gmail check asks before AURORA contacts Google.
- **What's stored**: only Google's tokens, encrypted with Windows' per-user encryption
  (`Data\gmail_signin.bin`). Emails are read when you ask and aren't saved by AURORA.
- **Read-only**: AURORA can't send, delete or change anything in your mail with this permission.
  Sending replies will be a separate permission, asked for later, and every email will need your
  approval before it's sent.
