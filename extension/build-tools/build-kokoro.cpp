// Build-only pinned Kokoro transformer. No model initialization or runtime code fetch.
#define PCRE2_CODE_UNIT_WIDTH 8
#include <pcre2.h>
#include <algorithm>
#include <fstream>
#include <iostream>
#include <iterator>
#include <memory>
#include <stdexcept>
#include <string>
#include <string_view>

namespace {
void replace_once(std::string& text, std::string_view from, std::string_view to) {
    const auto at = text.find(from);
    if (at == std::string::npos || text.find(from, at + from.size()) != std::string::npos)
        throw std::runtime_error("Pinned Kokoro source pattern differs: " + std::string(from.substr(0, 70)));
    text.replace(at, from.size(), to);
}
void replace_all(std::string& text, std::string_view from, std::string_view to) {
    std::size_t at = 0;
    while ((at = text.find(from, at)) != std::string::npos) {
        text.replace(at, from.size(), to);
        at += to.size();
    }
}
std::string universal_newlines(std::string_view source) {
    std::string result;
    result.reserve(source.size());
    for (std::size_t i = 0; i < source.size(); ++i) {
        if (source[i] == '\r') {
            result += '\n';
            if (i + 1 < source.size() && source[i + 1] == '\n') ++i;
        } else result += source[i];
    }
    return result;
}
void validate_imports(std::string_view text) {
    // Match the original Unicode L/N/_ boundary and Python whitespace set.
    // PCRE2 UTF validation is mandatory: malformed UTF-8 never reaches output.
    constexpr auto expression = R"REGEX((?<![\p{L}\p{N}_])import[\x{0009}-\x{000d}\x{001c}-\x{0020}\x{0085}\x{00a0}\x{1680}\x{2000}-\x{200a}\x{2028}\x{2029}\x{202f}\x{205f}\x{3000}]*\()REGEX";
    int error = 0;
    PCRE2_SIZE offset = 0;
    std::unique_ptr<pcre2_code, decltype(&pcre2_code_free)> pattern(
        pcre2_compile(reinterpret_cast<PCRE2_SPTR>(expression), PCRE2_ZERO_TERMINATED, PCRE2_UTF | PCRE2_UCP,
            &error, &offset, nullptr), pcre2_code_free);
    if (!pattern) throw std::runtime_error("Cannot compile Kokoro import guard");
    std::unique_ptr<pcre2_match_data, decltype(&pcre2_match_data_free)> match(
        pcre2_match_data_create_from_pattern(pattern.get(), nullptr), pcre2_match_data_free);
    if (!match) throw std::runtime_error("Cannot allocate Kokoro import guard");
    const auto status = pcre2_match(pattern.get(), reinterpret_cast<PCRE2_SPTR>(text.data()), text.size(),
        0, 0, match.get(), nullptr);
    if (status >= 0) throw std::runtime_error("External modules are disabled");
    if (status != PCRE2_ERROR_NOMATCH) throw std::runtime_error("Pinned Kokoro source has invalid UTF-8 or cannot be checked");
}
std::string build_kokoro(std::string_view input) {
    auto vendor = universal_newlines(input);
    replace_once(vendor, R"KOKORO(Ke=async(e,A,t)=>{if(!e&&!A&&Ue&&Ne&&Le(Ne))return[void 0,Ue];{let r="ort-wasm-simd-threaded.jsep.mjs",n=e??Ye(r,A),a=t&&n&&!Le(n,A),s=a?await Re(n):n??He(r,A);return[a?s:void 0,await je(s)]}})KOKORO", R"KOKORO(Ke=async()=>[void 0,Ue])KOKORO");
    replace_once(vendor, R"KOKORO(je=async e=>(await import(e)).default)KOKORO", R"KOKORO(je=async()=>{throw Error("External modules are disabled")})KOKORO");
    replace_all(vendor, R"KOKORO(import.meta.url)KOKORO", R"KOKORO("https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.5.1/dist/transformers.web.js")KOKORO");
    replace_all(vendor, R"KOKORO(Object(import.meta).url)KOKORO", R"KOKORO(null)KOKORO");
    replace_all(vendor, R"KOKORO(import.meta.dirname)KOKORO", R"KOKORO("")KOKORO");
    validate_imports(vendor);
    replace_once(vendor, R"KOKORO(/resolve/main/voices/)KOKORO", R"KOKORO(/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/)KOKORO");
    replace_once(vendor, R"KOKORO(progress_callback:r,dtype:A,device:t}),a=Hg.from_pretrained(e,{progress_callback:r}))KOKORO", R"KOKORO(progress_callback:r,dtype:A,device:t,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),a=Hg.from_pretrained(e,{progress_callback:r,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}))KOKORO");
    replace_once(vendor, R"KOKORO(export{Ef as KokoroTTS,kf as TextSplitterStream,Mf as env};)KOKORO", R"KOKORO(Wg.allowLocalModels=false;Wg.backends.onnx.wasm.numThreads=1;Wg.backends.onnx.wasm.proxy=false;return {KokoroTTS:Ef,env:Wg};)KOKORO");
    vendor = R"KOKORO(function loadBrowserKokoroLibrary(){
const fetch=(url,init)=>globalThis.fetch(url,{...init,credentials:"omit",referrerPolicy:"no-referrer"});
)KOKORO" + vendor + R"KOKORO(
}
)KOKORO";
    replace_once(vendor, R"KOKORO(function loadBrowserKokoroLibrary(){)KOKORO", R"KOKORO(function loadBrowserKokoroLibrary(onDevice){)KOKORO");
    replace_once(vendor, R"KOKORO(this.device=await A.requestDevice(r),this.adapterInfo=)KOKORO", R"KOKORO(this.device=await A.requestDevice(r),onDevice?.(this.device),this.adapterInfo=)KOKORO");
    replace_once(vendor, R"KOKORO(a={input_ids:e,style:new Vg("float32",n,[1,256]),speed:new Vg("float32",[t],[1])},{waveform:s}=await this.model(a);return new Rg(s.data,24e3))KOKORO", R"KOKORO(a={input_ids:e,style:new Vg("float32",n,[1,256]),speed:new Vg("float32",[t],[1])};let s;try{s=await this.model(a);return new Rg(new Float32Array(s.waveform.data),24e3)}finally{for(const e of [...Object.values(a),...Object.values(s??{})])try{e?.dispose?.()}catch{}})KOKORO");
    replace_once(vendor, R"KOKORO(const n=jg.from_pretrained(e,{progress_callback:r,dtype:A,device:t,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),a=Hg.from_pretrained(e,{progress_callback:r,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),s=await Promise.all([n,a]);return new Ef(...s))KOKORO", R"KOKORO(const a=await Hg.from_pretrained(e,{progress_callback:r,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"}),n=await jg.from_pretrained(e,{progress_callback:r,dtype:A,device:t,revision:"1939ad2a8e416c0acfeecc08a694d14ef25f2231"});return new Ef(n,a))KOKORO");
    replace_once(vendor, R"KOKORO(return {KokoroTTS:Ef,env:Wg};)KOKORO", R"KOKORO(return {KokoroTTS:Ef,env:Wg,nativeError:()=>{try{aA("ONNX native diagnostic")}catch(e){return e?.message||""}}};)KOKORO");
    return vendor;
}
std::string read_file(const char* name) {
    std::ifstream in(name, std::ios::binary);
    if (!in) throw std::runtime_error("Cannot open pinned Kokoro input");
    std::string text((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    if (in.bad()) throw std::runtime_error("Cannot read pinned Kokoro input");
    return text;
}
#ifdef CONTROL_KOKORO_TEST
void require(bool value, const char* message) { if (!value) throw std::runtime_error(message); }
void rejected(std::string_view input, const char* expected) {
    try { (void)build_kokoro(input); }
    catch (const std::runtime_error& error) {
        require(std::string_view(error.what()).find(expected) != std::string_view::npos, "Unexpected failure reason");
        return;
    }
    throw std::runtime_error("Invalid Kokoro fixture accepted");
}
void self_test(const std::string& source, const std::string& oracle) {
    const auto result = build_kokoro(source);
    require(source.size() == 2135146 && result.size() == 2136326 && result == oracle, "Pinned byte-exact oracle differs");
    require(result.find("function loadBrowserKokoroLibrary(onDevice){\n") == 0, "Pinned wrapper differs");
    constexpr std::string_view marker = "je=async e=>(await import(e)).default";
    auto missing = source;
    replace_once(missing, marker, "changed");
    rejected(missing, "source pattern differs");
    rejected(source + "\n" + std::string(marker), "source pattern differs");
    for (const auto* whitespace : {"", " ", "\xc2\x85", "\x1c", "\xe3\x80\x80"})
        rejected(source + "\nimport" + whitespace + "(\"external\")", "External modules are disabled");
    // Unicode word characters do not terminate a larger identifier, but a
    // combining mark is not a Python Unicode word character by itself.
    require(build_kokoro(source + "\n\xc3\xa9import(\"not-a-keyword\")").size() > result.size(), "Unicode letter boundary differs");
    rejected(source + "\n\xcc\x81import(\"external\")", "External modules are disabled");
    rejected(source + "\xc3\x28", "invalid UTF-8");
    std::string crlf;
    for (const auto ch : universal_newlines(source)) { if (ch == '\n') crlf += '\r'; crlf += ch; }
    require(build_kokoro(crlf) == result, "Universal newlines differ");
    auto bom_oracle = result;
    const auto bom_at = bom_oracle.find('\n', bom_oracle.find('\n') + 1) + 1;
    bom_oracle.insert(bom_at, "\xef\xbb\xbf");
    require(build_kokoro("\xef\xbb\xbf" + source) == bom_oracle, "BOM retention differs");
    std::cout << "Kokoro native exact bytes, pattern, Unicode and UTF-8 tests passed\n";
}
#endif
} // namespace

int main(int argc, char** argv) {
    try {
        if (argc != 3) throw std::runtime_error("Expected pinned input and output paths");
#ifdef CONTROL_KOKORO_TEST
        self_test(read_file(argv[1]), read_file(argv[2]));
#else
        const auto result = build_kokoro(read_file(argv[1]));
        std::ofstream out(argv[2], std::ios::binary | std::ios::trunc);
        if (!out || !out.write(result.data(), static_cast<std::streamsize>(result.size())))
            throw std::runtime_error("Cannot write Kokoro build output");
        out.close();
        if (!out) throw std::runtime_error("Cannot close Kokoro build output");
#endif
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
