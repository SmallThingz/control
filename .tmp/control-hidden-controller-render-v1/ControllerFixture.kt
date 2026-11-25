// Host doubles exercise exact extracted method bodies, not Android rendering.
object View { const val VISIBLE=0; const val GONE=8 }
object R { object string {
    const val rc_controller_saved_bridge=1; const val rc_controller_select_bridge=2
    const val rc_controller_saved=3; const val rc_controller_unavailable=4
    const val rc_controller_forget_failed=5; const val rc_controller_forgetting=6
    const val rc_controller_load_failed=7; const val rc_controller_save_failed=8
} }
enum class RememberedControllerKind { LOCAL, BRIDGE }
data class RememberedControllerProfile(val label:String, val kind:RememberedControllerKind, val origin:String?)
sealed class RememberedControllerRead<out T> {
    data class Ready<T>(val value:T):RememberedControllerRead<T>()
    object Missing:RememberedControllerRead<Nothing>()
    object Unavailable:RememberedControllerRead<Nothing>()
}
data class Input(val external:Boolean, val profile:Int, val ready:Boolean, val message:Int, val busy:Boolean, val otherVisible:Boolean)
open class Node(val owner:Fixture, val name:String, initial:Int=View.VISIBLE) {
    var rawVisibility=initial
    var visibility:Int
        get() { owner.hit("get:$name.visibility"); return rawVisibility }
        set(v) { owner.hit("set:$name.visibility=$v"); rawVisibility=v }
}
class Text(owner:Fixture):Node(owner,"note") {
    var rawText="stale hidden text"
    var text:String
        get() { owner.hit("get:note.text");return rawText }
        set(v) { owner.hit("set:note.text=$v");rawText=v }
}
class Content(val owner:Fixture, val rows:List<Node>) {
    val children:Sequence<Node> get() { owner.hit("children");return rows.asSequence() }
}
class Style(val owner:Fixture) {
    var enabled=false
    fun bindButton(button:Node, value:Boolean) { owner.hit("bind:${button.name}=$value");enabled=value }
}
class Exports(val owner:Fixture, val value:Boolean) {
    val busy:Boolean get() { owner.hit("exports.busy"); return value }
}
abstract class Fixture(val input:Input, val failAt:String?=null) {
    val calls=mutableListOf<String>()
    fun hit(s:String) { calls.add(s);if (s==failAt) error("injected:$s") }
    val externalBridge=input.external
    val originalRead:RememberedControllerRead<RememberedControllerProfile> = when(input.profile) {
        0 -> RememberedControllerRead.Missing
        1 -> RememberedControllerRead.Unavailable
        2 -> RememberedControllerRead.Ready(RememberedControllerProfile("local",RememberedControllerKind.LOCAL,null))
        else -> RememberedControllerRead.Ready(RememberedControllerProfile("bridge",RememberedControllerKind.BRIDGE,"https://bridge.example"))
    }
    val controllerRead get():RememberedControllerRead<RememberedControllerProfile> { hit("controllerRead");return originalRead }
    val controllerMetadataReady:Boolean get() { hit("metadataReady");return input.ready }
    val controllerMessage=input.message
    val exports=Exports(this,input.busy)
    val controllerSection=Node(this,"section")
    val controllerNote=Text(this)
    val forgetControllerButton=Node(this,"forget")
    val other=Node(this,"other",if(input.otherVisible) View.VISIBLE else View.GONE)
    val controllerContent=Content(this,listOf(other,controllerNote,forgetControllerButton))
    val style=Style(this)
    val unrelatedVisibleStatus="config_failed; unrelated error retained"
    fun getString(id:Int,vararg args:Any?):String { hit("resource:$id");return "res$id"+args.joinToString(prefix="[",postfix="]") }
    // @@SAVED_CONTROLLER@@
    abstract fun drive()
    fun snapshot()=listOf(controllerSection.rawVisibility,controllerNote.rawText,controllerNote.rawVisibility,
        forgetControllerButton.rawVisibility,style.enabled,unrelatedVisibleStatus,input,originalRead,controllerMessage)
}
// @@VARIANTS@@

data class Outcome(val calls:List<String>,val state:List<Any?>,val error:String?)
fun observed(f:Fixture):Outcome {
    val error=try { f.drive();null } catch(e:IllegalStateException) { e.message }
    return Outcome(f.calls.toList(),f.snapshot(),error)
}
fun main(args:Array<String>) {
    val variant=args.single();var passed=0;var failed=0;var enabledFailed=0
    fun checkCase(name:String, enabled:Boolean, f:()->Boolean) {
        val ok=try {f()}catch(t:Throwable){println("EXCEPTION $name ${t.message}");false}
        if(ok)passed++ else {failed++;if(enabled)enabledFailed++;println("FAIL $name")}
    }
    fun make(i:Input, fault:String?=null):Fixture=when(variant) {
        "candidate" -> Candidate(i,fault)
        "baseline-work-control" -> Baseline(i,fault)
        "late-guard" -> LateGuard(i,fault)
        "wrong-predicate" -> WrongPredicate(i,fault)
        "no-return" -> NoReturn(i,fault)
        else -> error("unknown variant")
    }
    val messages=listOf(0,R.string.rc_controller_forget_failed,R.string.rc_controller_forgetting,
        R.string.rc_controller_load_failed,R.string.rc_controller_save_failed)
    for(profile in 0..3)for(ready in listOf(false,true))for(message in messages)
    for(busy in listOf(false,true))for(other in listOf(false,true)) {
        val yes=Input(true,profile,ready,message,busy,other)
        checkCase("enabled-$yes",true) { observed(make(yes))==observed(Baseline(yes)) }
        val no=yes.copy(external=false)
        checkCase("hidden-$no",false) {
            val f=make(no);val before=f.snapshot();val after=observed(f)
            after.error==null && after.calls==listOf("set:section.visibility=8") &&
                after.state[0]==View.GONE && after.state.drop(1)==before.drop(1)
        }
    }
    // Compare exact first-error propagation on enabled route; disabled route must never touch it.
    val faults=listOf("controllerRead","metadataReady","resource:1","resource:5",
        "set:note.text=res1[https://bridge.example]\nres5[]","get:note.text","exports.busy",
        "bind:forget=false","children","get:other.visibility")
    for(fault in faults) {
        val yes=Input(true,3,true,5,true,false)
        checkCase("enabled-fault-$fault",true) { observed(make(yes,fault))==observed(Baseline(yes,fault)) }
        checkCase("hidden-fault-$fault",false) {
            val out=observed(make(yes.copy(external=false),fault))
            out.error==null && out.calls==listOf("set:section.visibility=8")
        }
    }
    // Repeated rendering performs no descendant work while hidden, even if parent starts visible.
    checkCase("hidden-repeat",false) {
        val f=make(Input(false,1,true,5,false,true));f.drive();f.drive()
        f.calls==listOf("set:section.visibility=8","set:section.visibility=8")
    }
    println("RESULT passed=$passed failed=$failed enabled_failed=$enabledFailed")
    if(failed>0)kotlin.system.exitProcess(1)
}
