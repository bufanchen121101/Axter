// IAxeronDoApi.aidl
// 【v1.6.0】Exported Device Owner API entry for third-party apps.
// Every call goes through DoApiInvoker.check() before execution:
//   - caller must not own the Device Owner privilege itself (Axter must be DO)
//   - apiId must not be in the deny list (DoApiDenyStore)
package frb.axeron.doapi;

interface IAxeronDoApi {
    /**
     * Execute one Device Owner API with Axter's DO identity.
     *
     * @param apiId "cmd:<name>" or "dpm:<method>(<param,types>)"
     * @param args  string arguments, converted by DoApiInvoker per parameter type
     * @return Bundle { code:Int, output:String }
     */
    Bundle execute(String apiId, in List<String> args);
}
