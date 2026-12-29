#pragma once

#include <QByteArray>
#include <QObject>
#include <QString>
#include <QThread>
#include <functional>
#include <memory>
#include <mutex>
#include <utility>
#include <mysync.h>

// One UI-owned worker, not another executable. A token belongs to exactly
// one synchronous library operation; retirement closes that original call.
// No account IDs, provider tokens or routing implementation live here.
class KeyboardSyncOffer final : public QObject {
    struct Job {
        std::mutex lock;
        mysync_cancel *active = nullptr;
        bool stopped = false;
        mysync_status result = MYSYNC_INTERNAL;

        void retire() {
            const std::lock_guard guard(lock);
            stopped = true;
            if (active)
                mysync_v1_cancel_request(active);
        }
        template<typename Operation>
        mysync_status invoke(Operation operation) {
            auto *cancel = mysync_v1_cancel_new();
            if (!cancel)
                return MYSYNC_INTERNAL;
            {
                const std::lock_guard guard(lock);
                if (stopped) {
                    mysync_v1_cancel_free(cancel);
                    return MYSYNC_CANCELLED;
                }
                active = cancel;
            }
            auto status = operation(cancel);
            {
                // Cancellation and free must never race on the original token.
                const std::lock_guard guard(lock);
                active = nullptr;
            }
            mysync_v1_cancel_free(cancel);
            return status;
        }
        void run(const QByteArray &proof) {
            if (mysync_v1_abi_version() != 1u) {
                result = MYSYNC_UNAVAILABLE;
                return;
            }
            mysync_client *raw = nullptr;
            mysync_identity identity{};
            result = invoke([&](mysync_cancel *cancel) {
                return mysync_v1_client_open(cancel, &raw, &identity);
            });
            const std::unique_ptr<mysync_client, decltype(&mysync_v1_client_free)>
                client(raw, mysync_v1_client_free);
            if (result != MYSYNC_OK)
                return;
            if (!client) {
                result = MYSYNC_INTERNAL;
                return;
            }
            // The provider derives its own current, authenticated Android
            // recipients and ensures the exact registration. No local ID,
            // endpoint, app claim or user clipboard payload is passed.
            result = invoke([&](mysync_cancel *cancel) {
                const mysync_slice bytes{
                    reinterpret_cast<const uint8_t *>(proof.constData()),
                    static_cast<size_t>(proof.size())
                };
                return mysync_v1_keyboard_offer(client.get(), cancel, bytes);
            });
        }
    };

    std::shared_ptr<Job> job_;
    QThread *thread_ = nullptr;

public:
    KeyboardSyncOffer() = default;
    ~KeyboardSyncOffer() override { retire(); }
    void retire() {
        if (!thread_)
            return;
        // Do not let a late queued result update a window or successor owner.
        QObject::disconnect(thread_, nullptr, this, nullptr);
        job_->retire();
        thread_->wait();
        delete thread_;
        thread_ = nullptr;
        job_.reset();
    }
    bool active() const { return thread_ != nullptr; }
    bool offer(QByteArray proof, std::function<void(mysync_status)> completed) {
        if (active() || proof.size() != 128)
            return false;
        auto job = std::make_shared<Job>();
        auto *thread = QThread::create([job, proof = std::move(proof)] {
            job->run(proof);
        });
        job_ = job;
        thread_ = thread;
        QObject::connect(thread, &QThread::finished, this,
            [this, thread, job, completed = std::move(completed)] {
                if (thread_ != thread || job_ != job)
                    return;
                thread->wait();
                const auto result = job->result;
                thread_ = nullptr;
                job_.reset();
                delete thread;
                completed(result);
            });
        thread->start();
        return true;
    }
    static QString status(mysync_status status) {
        switch (status) {
        case MYSYNC_OK: return QStringLiteral("Offer sent; awaiting phone");
        case MYSYNC_ABSENT: return QStringLiteral("No linked phone available");
        case MYSYNC_UNKNOWN: return QStringLiteral("Offer result unavailable");
        case MYSYNC_UNAVAILABLE: return QStringLiteral("MySync unavailable");
        case MYSYNC_ACCOUNT_CHANGED: return QStringLiteral("MySync account or device changed");
        case MYSYNC_REJECTED: return QStringLiteral("Keyboard registration or offer rejected");
        case MYSYNC_BUSY: return QStringLiteral("MySync is busy");
        case MYSYNC_CANCELLED: return QStringLiteral("Keyboard offer cancelled");
        case MYSYNC_INVALID: return QStringLiteral("Invalid keyboard offer");
        default: return QStringLiteral("MySync offer failed");
        }
    }
};
