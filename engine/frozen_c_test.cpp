#include "frozen_c.hpp"
#include <cassert>
#include <cstdio>
#include <openssl/evp.h>
#include <openssl/sha.h>
using namespace kb::frozen_c;
int main(int argc,char** argv){
 // Parser's format/signature boundary is independent from deliberate
 // verifier stubs; only unit test callbacks, never production admission.
 const std::string exact=std::string(Catalog::header)+"32:"+std::string(64,'a')+"\n";
 const std::string sig(256,'s');
 int called=0;
 auto trusted=[&](std::string_view m,std::string_view s){++called;return m==exact&&s==sig;};
 auto accepted=Catalog::verified(exact,sig,trusted);
 assert(accepted.noticeBytes()==32&&accepted.noticeSha()==std::string(64,'a')&&called==1);
 auto reject=[&](std::string_view m,std::string_view s){bool rejected=false;try{(void)Catalog::verified(m,s,trusted);}catch(const std::runtime_error&){rejected=true;}assert(rejected);};
 reject(exact+"\n",sig);reject(exact,sig.substr(1));reject(exact,std::string(256,'x'));
 reject(std::string(Catalog::header)+"032:"+std::string(64,'a')+"\n",sig);
 assert(!productionEnabled&&std::string_view(modelId).substr(0,7)=="cpack2-");
 bool failed=false;try{(void)FileIdentity::read(-1);}catch(const std::runtime_error&){failed=true;}assert(failed);
 // Actual RSA test key generated in process, not a product release key.
 EVP_PKEY_CTX* gen=EVP_PKEY_CTX_new_id(EVP_PKEY_RSA,nullptr);assert(gen&&EVP_PKEY_keygen_init(gen)==1);
 EVP_PKEY* key=nullptr;assert(EVP_PKEY_keygen(gen,&key)==1);EVP_PKEY_CTX_free(gen);
 EVP_MD_CTX* signer=EVP_MD_CTX_new();assert(signer&&EVP_DigestSignInit(signer,nullptr,EVP_sha256(),nullptr,key)==1);
 std::string signedBytes(256,'\0');size_t signatureSize=signedBytes.size();
 assert(EVP_DigestSign(signer,reinterpret_cast<unsigned char*>(signedBytes.data()),&signatureSize,reinterpret_cast<const unsigned char*>(exact.data()),exact.size())==1&&signatureSize==256);
 EVP_MD_CTX_free(signer);
 auto realVerify=[&](std::string_view input,std::string_view signature){
  EVP_MD_CTX* verifier=EVP_MD_CTX_new();assert(verifier);
  bool ok=EVP_DigestVerifyInit(verifier,nullptr,EVP_sha256(),nullptr,key)==1&&EVP_DigestVerify(verifier,reinterpret_cast<const unsigned char*>(signature.data()),signature.size(),reinterpret_cast<const unsigned char*>(input.data()),input.size())==1;
  EVP_MD_CTX_free(verifier);return ok;
 };
 assert(Catalog::verified(exact,signedBytes,realVerify).noticeBytes()==32);
 bool bad=false;auto altered=signedBytes;altered[0]^=1;
 try{(void)Catalog::verified(exact,altered,realVerify);}catch(const std::runtime_error&){bad=true;}assert(bad);EVP_PKEY_free(key);
 std::puts("FROZEN_C_CATALOG_EXACT_SHAPE_SIGNATURE_CALLBACK_AND_FD_REJECTION_PASS");
 if(argc==1)return 0;
 assert(argc==3); // exact private 0400 pack and owned fixture directory
 const int fd=open(argv[1],O_RDONLY|O_CLOEXEC|O_NOFOLLOW);assert(fd>=0);
 Cache own;int verifications=0;
 auto digest=[&](const uint8_t* bytes,size_t length,const char* expected){
  ++verifications;unsigned char raw[SHA256_DIGEST_LENGTH];assert(SHA256(bytes,length,raw));
  std::string hex;constexpr char chars[]="0123456789abcdef";
  for(auto c:raw){hex+=chars[c>>4];hex+=chars[c&15];}return hex==expected;
 };
 auto one=own.open(fd,digest),two=own.open(fd,digest);assert(one==two&&verifications==1);close(fd);
 // A sparse same-size fixture, never a second selected model copy.
 std::string otherPath=std::string(argv[2])+"/other-XXXXXX";
 auto mutablePath=std::vector<char>(otherPath.begin(),otherPath.end());mutablePath.push_back(0);
 int writable=mkstemp(mutablePath.data());assert(writable>=0&&ftruncate(writable,packBytes)==0);
 int ro=open(mutablePath.data(),O_RDONLY|O_CLOEXEC|O_NOFOLLOW);assert(ro>=0);
 bool rejected=false;try{(void)FileIdentity::read(ro);}catch(const std::runtime_error&){rejected=true;}assert(rejected);
 assert(fchmod(writable,0400)==0);close(writable);
 rejected=false;try{(void)own.open(ro,digest);}catch(const std::runtime_error&){rejected=true;}
 assert(rejected&&verifications==1); // different live inode not admitted or hashed
 {
 // Both owners still refer to the original mapped descriptor, no duplicate
 // native weights after closing the caller's input descriptor.
 Query query(one);std::array<std::string_view,3> history{"","",""};
 assert(query.begin(1));query.cancel(1);assert(query.rank(1,Mode::Prefix,"quix",history,nullptr).state==State::Cancelled);
 assert(!query.begin(1)&&query.begin(2));
 assert(query.rank(2,Mode::Prefix,"\xc3\xa9",history,nullptr).state==State::Unsupported);
 assert(query.begin(3));auto result=query.rank(3,Mode::Prefix,"quix",history,nullptr);
 assert(result.state==State::Complete&&result.ticket==3);
 for(auto hit:result.hits)assert(!query.word(hit.id,Mode::Prefix).empty()&&std::isfinite(hit.score));
 assert(query.begin(4));auto c=query.rank(4,Mode::Context,"",history,nullptr);assert(c.state==State::Complete);
 for(auto hit:c.hits)assert(hit.id>=2&&!query.word(hit.id,Mode::Context).empty());
 }
 one.reset();two.reset();
 rejected=false;try{(void)own.open(ro,digest);}catch(const std::runtime_error&){rejected=true;}
 assert(rejected&&verifications==2); // retired cache re-verifies different inode, bad contents refused
 close(ro);assert(unlink(mutablePath.data())==0);
 std::puts("FROZEN_C_ONE_VERIFIED_MAPPING_SHARED_NETWORK_CANCEL_AND_TYPED_HEADS_PASS");

}
