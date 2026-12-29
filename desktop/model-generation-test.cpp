#include "predict.h"
#include "model_cache.h"
#include <cassert>
#include <iostream>
int main(int argc,char**argv){
 QCoreApplication app(argc,argv);assert(argc==3);
 qputenv("XDG_DATA_HOME",QByteArray(argv[1]));
 QDir().mkpath(dataDir()+"/keyboard-models");
 auto a=batches::base;
 // Two actual native Banks, one owned private synthetic encoder change.
 QString aDir=argv[2],bDir=QString(argv[1])+"/model-b";
 QFile manifest(aDir+"/catalog.json");assert(manifest.open(QIODevice::ReadOnly));
 auto original=QJsonDocument::fromJson(manifest.readAll()).object();
 keyboardModels::Catalog ca;assert(keyboardModels::parse(QJsonDocument(original).toJson(),ca)&&keyboardModels::compatible(ca));
 assert(QDir().mkpath(bDir));
 auto parts=original["files"].toArray();
 for(int i=0;i<parts.size();i++){
  auto f=parts[i].toObject();auto name=f["name"].toString();
  if(name!="fusion.bin"){assert(QFile::link(aDir+"/"+name,bDir+"/"+name));continue;}
  QFile source(aDir+"/"+name);assert(source.open(QIODevice::ReadOnly));auto bytes=source.readAll();assert(bytes.size()==64);
  // Exact structural format remains valid, but encoder fingerprint differs.
  bytes[0]=char(bytes[0]^1);QFile dest(bDir+"/"+name);assert(dest.open(QIODevice::WriteOnly)&&dest.write(bytes)==64);
  f["sha256"]=QString::fromLatin1(QCryptographicHash::hash(bytes,QCryptographicHash::Sha256).toHex());parts[i]=f;
 }
 original["files"]=parts;original["version"]=2;original["release"]="keyboard-model-v2";
 QList<QPair<QString,QString>> hashes;
 for(auto part:parts){auto f=part.toObject();if(f["name"]!="NOTICE.txt")hashes.append({f["name"].toString(),f["sha256"].toString()});}
 std::sort(hashes.begin(),hashes.end(),[](auto &x,auto &y){return x.first<y.first;});
 QCryptographicHash hash(QCryptographicHash::Sha256);
 for(auto &f:hashes)hash.addData((f.first+":"+f.second+"\n").toUtf8());
 auto digest=QString::fromLatin1(hash.result().toHex()),b="batch1-"+digest;
 original["weightsDigest"]=digest;original["modelId"]=a;
 keyboardModels::Catalog cb;assert(keyboardModels::parse(QJsonDocument(original).toJson(),cb)&&!keyboardModels::compatible(cb));
 original["modelId"]=b;
 assert(keyboardModels::parse(QJsonDocument(original).toJson(),cb)&&keyboardModels::compatible(cb)&&keyboardModels::valid(bDir,cb));
 kb::Engine bankA,bankB;bankA.bank=keyboardModels::load(aDir,ca.modelId);bankB.bank=keyboardModels::load(bDir,cb.modelId);
 assert(bankA.bank&&bankB.bank&&bankA.bank->modelId==a.toStdString()&&bankB.bank->modelId==b.toStdString());
 auto rowA=bankA.evidence("hello","world","",1),rowB=bankB.evidence("hello","world","",1);
 assert(rowA.size()==kb::SampleBytes&&rowB.size()==kb::SampleBytes);
 assert(batches::active()==a&&batches::validId(b));
 assert(batches::setting(a,"trained")=="trained"&&batches::setting(b,"trained")!="trained");
 // Actual fixed-size synthetic encoded evidence, not real text/account data.

 for(int i=0;i<128;i++)batches::enqueue(rowA,a);
 assert(batches::files(a).size()==1&&batches::files(b).isEmpty());
 batches::processLocal();assert(batches::files(a).isEmpty());
 auto learnedA=batches::checkpoint(a);assert(learnedA.contains("projection"));
 for(int i=0;i<128;i++)batches::enqueue(rowA,a);
 assert(batches::files(a).size()==1);
 assert(keyboardModels::activeIdentity(dataDir()+"/keyboard-models",b));
 assert(batches::active()==b&&batches::checkpoint().isEmpty());
 // A's pending batch and checkpoint remain parked when local device is B.
 batches::processLocal();assert(batches::files(a).size()==1&&batches::checkpoint(a)==learnedA);
 QJsonObject req{{"base",a},{"desktopHash",batches::digest("")},{"phoneHash",batches::digest("")},{"words",""},{"seen",""},{"modelHash",batches::digest("")}},reply;
 batches::exchange(req,reply);assert(reply.isEmpty()&&batches::checkpoint(a)==learnedA&&batches::files(a).size()==1);
 // Both devices now request B, checkpoint created only in B namespace.
 req["base"]=b;reply={};batches::exchange(req,reply);assert(reply["base"]==b);
 for(int i=0;i<128;i++)batches::enqueue(rowB,b);
 batches::processLocal();auto learnedB=batches::checkpoint(b);assert(learnedB["base"]==b&&learnedB.contains("projection"));
 assert(batches::checkpoint(a)==learnedA&&batches::files(a).size()==1);
 // A comes back: old exact queue resumes rather than deleting or replaying B.
 assert(keyboardModels::activeIdentity(dataDir()+"/keyboard-models",a));
 assert(batches::active()==a);
 batches::processLocal();assert(batches::files(a).isEmpty()&&batches::checkpoint(a).contains("projection")&&batches::checkpoint(b)==learnedB);
 std::cout<<"ACTUAL_GENERATION_SCOPED_VERIFIED_BANKS_BATCHES_PASS"<<std::endl;
}
