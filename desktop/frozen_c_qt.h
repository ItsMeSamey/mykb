#pragma once
#include <QtCore>
#include <memory>
#include <array>
#include <optional>

namespace keyboardModels::frozen {
// Pin the signed supplement independently of the V1 catalog.
inline constexpr char approvedCatalogSha256[]="ac5a4821c2f5884b9326e137962b122e468bfca622bc06dc268e7485530db9e0";
inline constexpr bool supplementEnabled=sizeof(approvedCatalogSha256)==65;
inline constexpr bool productionEnabled=false; // unrestricted raw C heads
inline constexpr char identity[]="cpack2-0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064";
enum class Head:uint8_t{Prefix,Correction,Gesture,Context};
struct Hit{uint32_t id;QString word;float rawScore;};
struct Result{quint64 generation,ticket;bool supported;QList<Hit> hits;};
// No V1 Bank, projection, training data or confidence exposed. All native
// operations except cancel/retire belong to the existing keyboard worker.
class Candidate final{
 struct Owner;std::unique_ptr<Owner> owner_;
 explicit Candidate(std::unique_ptr<Owner>);
 friend std::unique_ptr<Candidate> prepareCandidate(QString,QByteArray,QByteArray,QByteArray,quint64);
public:
 ~Candidate();
 Candidate(const Candidate&)=delete;Candidate& operator=(const Candidate&)=delete;
 std::optional<Result> query(quint64 ticket,Head,const QString& prefix,const std::array<QString,3>& history,const std::array<float,65>* trace=nullptr);
 void cancel(quint64 ticket);
};
// Exact public release key comes only from trusted owner-provisioned
// configuration. No key shipped or selected by a catalog; no ordinary
// Loader caller or active-model write until qualified. Uses same disk lock.
std::unique_ptr<Candidate> prepareCandidate(QString root,QByteArray manifest,QByteArray signature,QByteArray trustedSigningKey,quint64 ownerGeneration);
std::unique_ptr<Candidate> official();
}
