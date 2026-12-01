package app.jubudu.work

class FakePackResortGate : PackResortGate {
    var needed = false
    var marked = 0

    override suspend fun needed(): Boolean = needed

    override suspend fun markResorted() {
        marked++
    }
}
