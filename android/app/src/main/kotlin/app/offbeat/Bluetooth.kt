package app.offbeat

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import app.offbeat.bmap.Buds
import app.offbeat.bmap.Frame
import app.offbeat.bmap.Link
import app.offbeat.bmap.Models
import app.offbeat.bmap.Session
import java.io.IOException
import java.util.UUID

const val TAG = "Offbeat"

/** Finding the paired buds and opening the control channel. Never pairs, scans or connects audio. */
@SuppressLint("MissingPermission")
object Bluetooth {
    private val SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    private val BMAP = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")

    /** Paired Bose devices. LE Audio adds a second "LE-..." entry that has no control channel, so it goes last. */
    fun paired(adapter: BluetoothAdapter): List<BluetoothDevice> = adapter.bondedDevices.orEmpty()
        .filter(::looksLikeBose)
        .sortedBy { it.name.orEmpty() }
        .sortedBy { it.type == BluetoothDevice.DEVICE_TYPE_LE }
        .sortedBy { !isConnected(it) }

    /** Every paired audio device, for buds that were renamed. */
    fun pairedAudio(adapter: BluetoothAdapter): List<BluetoothDevice> = adapter.bondedDevices.orEmpty()
        .filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO || looksLikeBose(it) }
        .sortedBy { it.name.orEmpty() }

    private fun looksLikeBose(d: BluetoothDevice) =
        "bose" in d.name.orEmpty().lowercase() || d.uuids.orEmpty().any { it.uuid == BMAP }

    /** Hidden but long standing call. When it is gone, assume connected and let the attempt decide. */
    fun isConnected(d: BluetoothDevice): Boolean = try {
        d.javaClass.getMethod("isConnected").invoke(d) as Boolean
    } catch (_: ReflectiveOperationException) {
        true
    }

    /** The level Android got over the call profile, or null when it has none. Hidden, like the one above. */
    fun battery(d: BluetoothDevice): Int? = try {
        (d.javaClass.getMethod("getBatteryLevel").invoke(d) as Int).takeIf { it in 0..100 }
    } catch (_: ReflectiveOperationException) {
        null
    }

    /**
     * Tries the likely channels until one answers as BMAP. The insecure socket is used first because
     * asking for a fresh authentication while the buds are still connecting can upset the pairing.
     */
    fun open(d: BluetoothDevice, lastChannel: Int, onPush: (Frame) -> Unit, onClosed: () -> Unit): Pair<Buds, Int> {
        val channels = (listOf(lastChannel).filter { it > 0 } + Models.channelsFor(d.name)).distinct()
        var last: Exception = IOException("no channel answered")
        // Buds refuse a new connection for a second or two after the last one closed.
        repeat(3) { round ->
            if (round > 0) Thread.sleep(1200)
            for (ch in channels) for (secure in listOf(false, true)) {
                if (secure && round == 0) continue
                try {
                    val buds = attach(byChannel(d, ch, secure), onPush, onClosed)
                    if (buds != null) return buds to ch
                } catch (e: IOException) {
                    last = e
                } catch (e: ReflectiveOperationException) {
                    last = e
                }
                Log.d(TAG, "channel $ch secure=$secure: ${last.message}")
            }
            try {
                attach(d.createInsecureRfcommSocketToServiceRecord(SPP), onPush, onClosed)?.let { return it to 0 }
            } catch (e: IOException) {
                last = e
            }
        }
        throw IOException(last.message, last)
    }

    private fun byChannel(d: BluetoothDevice, channel: Int, secure: Boolean): BluetoothSocket {
        val name = if (secure) "createRfcommSocket" else "createInsecureRfcommSocket"
        return d.javaClass.getMethod(name, Int::class.javaPrimitiveType).invoke(d, channel) as BluetoothSocket
    }

    private fun attach(socket: BluetoothSocket, onPush: (Frame) -> Unit, onClosed: () -> Unit): Buds? {
        try {
            socket.connect()
        } catch (e: Exception) {
            // Some phones throw a SecurityException after the socket is already up.
            if (!(e is SecurityException && socket.isConnected)) {
                runCatching { socket.close() }
                throw if (e is IOException) e else IOException(e)
            }
        }
        val buds = Buds(Session(Link(socket.inputStream, socket.outputStream, socket), onPush, onClosed))
        try {
            if (buds.hello()) return buds
        } catch (_: IOException) {
        }
        buds.close()
        return null
    }

    fun adapter(c: Context): BluetoothAdapter? =
        (c.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
}
