// P6 local inference for pinned llama.cpp b5046. Reads two anonymous inherited FDs.
// One process/clean context per model turn; stdout is exactly the model's sampled text.
#include "llama.h"
#include "ggml.h"
#include "ggml-backend.h"
#include <algorithm>
#include <atomic>
#include <sys/prctl.h>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <unistd.h>

static std::string read_bounded(int fd,size_t cap) {
    std::string s; char buf[2048];
    for (;;) {
        ssize_t n=read(fd,buf,sizeof(buf));
        if(n<0&&errno==EINTR)continue;
        if(n<0 || s.size()+static_cast<size_t>(n)>cap)std::exit(12);
        if(n==0)break;
        s.append(buf,static_cast<size_t>(n));
    }
    if(s.empty() || s.find('\0')!=std::string::npos)std::exit(12);
    return s;
}
// The sole enabled native diagnostic sink: warnings and errors go to the adapter's
// in-memory audit pipe; ordinary progress/debug logging is disabled, never sent to disk.
static void diagnostics(enum ggml_log_level l,const char *s,void*) {
    static std::atomic<unsigned> total{0};
    if(l==GGML_LOG_LEVEL_WARN || l==GGML_LOG_LEVEL_ERROR) {
        size_t n=std::strlen(s);if(n>8192 || total.fetch_add(static_cast<unsigned>(n))+n>12000)std::_Exit(19);
        std::fputs(s,stderr);
    }
}
int main(int argc,char **argv) {
    if(argc!=5 || prctl(PR_SET_DUMPABLE,0,0,0,0)!=0)return 10;
    int threads=std::atoi(argv[4]);if(threads<1||threads>16)return 10;
    std::string prompt=read_bounded(std::atoi(argv[2]),15800);
    std::string grammar=read_bounded(std::atoi(argv[3]),18000);
    llama_log_set(diagnostics,nullptr);ggml_log_set(diagnostics,nullptr);
    std::fputs("p6-native-diagnostic-live\n",stderr);
    llama_backend_init();
    ggml_backend_dev_t devs[]={ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU),nullptr};
    if(!devs[0])return 11;
    auto mp=llama_model_default_params();mp.n_gpu_layers=0;mp.devices=devs;mp.use_mmap=true;
    auto model=llama_model_load_from_file(argv[1],mp);if(!model)return 13;
    auto vocab=llama_model_get_vocab(model);
    const int n=-llama_tokenize(vocab,prompt.data(),prompt.size(),nullptr,0,true,true);
    if(n<=0 || n>15802)return 14;
    std::vector<llama_token> tokens(n);
    if(llama_tokenize(vocab,prompt.data(),prompt.size(),tokens.data(),n,true,true)!=n)return 14;
    auto cp=llama_context_default_params();cp.n_ctx=static_cast<uint32_t>(n+162);cp.n_batch=512;
    cp.n_threads=threads;cp.n_threads_batch=threads;cp.no_perf=true;
    auto ctx=llama_init_from_model(model,cp);if(!ctx)return 15;
    for(int p=0;p<n;){int k=std::min(n-p,512);auto batch=llama_batch_get_one(tokens.data()+p,k);
        if(llama_decode(ctx,batch))return 16;p+=k;}
    auto sp=llama_sampler_chain_default_params();sp.no_perf=true;
    auto chain=llama_sampler_chain_init(sp);auto g=llama_sampler_init_grammar(vocab,grammar.data(),"root");
    if(!chain||!g)return 17;
    llama_sampler_chain_add(chain,g);llama_sampler_chain_add(chain,llama_sampler_init_greedy());
    bool eos=false;int total=0;
    for(int i=0;i<160;i++){
        auto id=llama_sampler_sample(chain,ctx,-1); // b5046 accepts the sampled ID into the grammar here.
        if(llama_vocab_is_eog(vocab,id)){eos=true;break;}
        char buf[4096];int k=llama_token_to_piece(vocab,id,buf,sizeof(buf),0,false);
        if(k<0 || (total+=k)>8192)return 18;
        if(std::fwrite(buf,1,k,stdout)!=static_cast<size_t>(k))return 20;
        std::fflush(stdout);
        auto batch=llama_batch_get_one(&id,1);if(llama_decode(ctx,batch))return 16;
    }
    llama_sampler_free(chain);llama_free(ctx);llama_model_free(model);llama_backend_free();
    return eos?0:21;
}
