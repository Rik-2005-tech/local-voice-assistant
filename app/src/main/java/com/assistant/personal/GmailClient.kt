package com.assistant.personal

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object GmailClient {

    private fun readUntilTag(reader: BufferedReader, tag: String): List<String> {
        val lines = mutableListOf<String>()
        while (true) {
            val line = reader.readLine() ?: break
            lines.add(line)
            if (line.startsWith("$tag ")) break
        }
        return lines
    }

    suspend fun fetchInbox(
        emailAddress: String,
        appPassword: String,
        limit: Int = 15,
        vipSet: Set<String> = emptySet()
    ): Result<List<ScoredEmail>> = withContext(Dispatchers.IO) {
        val cleanEmail = emailAddress.trim()
        val cleanPw = appPassword.filterNot { it.isWhitespace() }
        if (cleanEmail.isBlank() || cleanPw.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter Gmail address and 16-char App Password."))
        }

        var socket: SSLSocket? = null
        try {
            socket = (SSLSocketFactory.getDefault().createSocket("imap.gmail.com", 993) as SSLSocket).apply {
                soTimeout = 15000
                startHandshake()
            }
            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))

            reader.readLine() // * OK greeting

            fun sendCmd(tag: String, cmd: String): List<String> {
                writer.write("$tag $cmd\r\n")
                writer.flush()
                return readUntilTag(reader, tag)
            }

            val escapedPw = cleanPw.replace("\\", "\\\\").replace("\"", "\\\"")
            val loginRes = sendCmd("A1", "LOGIN \"$cleanEmail\" \"$escapedPw\"")
            if (loginRes.none { it.startsWith("A1 OK") }) {
                return@withContext Result.failure(
                    IllegalStateException("Gmail rejected login. Use a 16-char Google App Password.")
                )
            }

            sendCmd("A2", "SELECT \"INBOX\"")
            val searchRes = sendCmd("A3", "SEARCH ALL")
            val searchLine = searchRes.firstOrNull { it.startsWith("* SEARCH") }.orEmpty()
            val ids = searchLine.removePrefix("* SEARCH").trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .takeLast(limit)
                .reversed()

            val results = mutableListOf<ScoredEmail>()
            ids.forEachIndexed { idx, seqId ->
                val tag = "F$idx"
                val fetchLines = sendCmd(
                    tag,
                    "FETCH $seqId (FLAGS BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE)] BODY.PEEK[TEXT]<0.600>)"
                )
                val joined = fetchLines.joinToString("\n")
                val isUnread = !joined.contains("\\Seen")
                val from = Regex("^From:\\s*(.+)$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
                    .find(joined)?.groupValues?.get(1)?.trim() ?: "Unknown Sender"
                val subject = Regex("^Subject:\\s*(.+)$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
                    .find(joined)?.groupValues?.get(1)?.trim() ?: "(No Subject)"
                val date = Regex("^Date:\\s*(.+)$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
                    .find(joined)?.groupValues?.get(1)?.trim().orEmpty()

                val preview = fetchLines
                    .filterNot {
                        it.startsWith("*") || it.startsWith(tag) ||
                            it.startsWith("From:", true) || it.startsWith("Subject:", true) ||
                            it.startsWith("Date:", true) || it == ")"
                    }
                    .joinToString(" ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(240)

                val item = EmailItem(
                    id = seqId,
                    from = from,
                    subject = subject,
                    date = date,
                    preview = preview,
                    isUnread = isUnread
                )
                results.add(ImportanceScorer.scoreEmail(item, vipSet))
            }

            sendCmd("A99", "LOGOUT")
            Result.success(results.sortedByDescending { it.score })
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    suspend fun sendEmail(
        fromEmail: String,
        appPassword: String,
        toEmail: String,
        subject: String,
        body: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanEmail = fromEmail.trim()
        val cleanPw = appPassword.filterNot { it.isWhitespace() }
        if (cleanEmail.isBlank() || cleanPw.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Gmail credentials not configured."))
        }

        var socket: SSLSocket? = null
        try {
            socket = (SSLSocketFactory.getDefault().createSocket("smtp.gmail.com", 465) as SSLSocket).apply {
                soTimeout = 15000
                startHandshake()
            }
            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))

            fun expectCode(expectedPrefix: String): String {
                var last = ""
                while (true) {
                    val line = reader.readLine() ?: break
                    last = line
                    if (line.length >= 4 && line[3] == ' ') break
                }
                if (!last.startsWith(expectedPrefix)) {
                    throw IllegalStateException("SMTP error: $last")
                }
                return last
            }

            fun sendLine(line: String) {
                writer.write("$line\r\n")
                writer.flush()
            }

            expectCode("220")
            sendLine("EHLO localhost")
            expectCode("250")
            sendLine("AUTH LOGIN")
            expectCode("334")
            sendLine(Base64.encodeToString(cleanEmail.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            expectCode("334")
            sendLine(Base64.encodeToString(cleanPw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            expectCode("235")

            sendLine("MAIL FROM:<$cleanEmail>")
            expectCode("250")
            sendLine("RCPT TO:<${toEmail.trim()}>")
            expectCode("250")
            sendLine("DATA")
            expectCode("354")

            writer.write("From: $cleanEmail\r\n")
            writer.write("To: ${toEmail.trim()}\r\n")
            writer.write("Subject: $subject\r\n")
            writer.write("Content-Type: text/plain; charset=UTF-8\r\n\r\n")
            writer.write(body.replace("\n.", "\n.."))
            writer.write("\r\n.\r\n")
            writer.flush()
            expectCode("250")

            sendLine("QUIT")
            Result.success("Sent email to $toEmail")
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }
}
