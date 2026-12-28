// Actual native Qt modal and local socket, exclusively in an owned private
// Wayland fixture. No real provider/account/service or host runtime is used.
#include <QtWidgets>
#include <QElapsedTimer>
#include <QThread>
#include <QLocalServer>
#include <QPointer>
#include <smallthingz/desktop_ui.hpp>
#include <smallthingz/widgets.hpp>
#include <functional>
#include <memory>
#include <cstdio>
#include "../owner_approval.h"

struct ControlOwnerReviewFixture {
    static constexpr quint16 firstPort=43191, secondPort=43192;
    static const QString &firstOrigin() { static const QString value="https://owner-fixture.invalid"; return value; }
    static const QString &secondOrigin() { static const QString value="https://replacement-fixture.invalid"; return value; }
    static QString runtime() { return QString("/run/user/%1").arg(::geteuid()); }
    static bool check(bool ok,const char *why) {
        if (!ok) std::fprintf(stderr,"%s\n",why);
        return ok;
    }
    static bool waitFor(const std::function<bool()> &done,int milliseconds=3000) {
        QElapsedTimer elapsed; elapsed.start();
        while (!done() && elapsed.elapsed()<milliseconds) {
            QCoreApplication::processEvents(QEventLoop::AllEvents,10);
            QThread::msleep(5);
        }
        return done();
    }
    struct Service {
        QLocalServer server;
        QVector<QJsonObject> requests;
        QString path, origin;
        bool valid=true;
        bool start(quint16 port,const QString &expected) {
            origin=expected;
            path=runtime()+QString("/control-owner-%1.sock").arg(port);
            if (QFileInfo::exists(path)) return false;
            server.setSocketOptions(QLocalServer::UserAccessOption);
            QObject::connect(&server,&QLocalServer::newConnection,&server,[this] {
                while (auto socket=server.nextPendingConnection()) {
                    auto input=std::make_shared<QByteArray>();
                    auto read=[this,socket,input] {
                        *input+=socket->readAll();
                        if (input->size()>4096) {valid=false;socket->abort();return;}
                        const auto newline=input->indexOf('\n');
                        if (newline<0) return;
                        QJsonParseError error;
                        const auto doc=QJsonDocument::fromJson(input->left(newline),&error);
                        if (newline!=input->size()-1 || error.error!=QJsonParseError::NoError ||
                            !doc.isObject() || doc.object()["origin"].toString()!=origin) {
                            valid=false;socket->abort();return;
                        }
                        requests.append(doc.object());
                        input->clear();
                        const auto response=QJsonDocument(QJsonObject{
                            {"origin",origin},{"ok",true},{"reviews",QJsonArray{}},{"clients",QJsonArray{}}
                        }).toJson(QJsonDocument::Compact)+"\n";
                        if (socket->write(response)!=response.size()) valid=false;
                        socket->flush();
                    };
                    QObject::connect(socket,&QLocalSocket::readyRead,socket,read);
                    QObject::connect(socket,&QLocalSocket::disconnected,socket,&QObject::deleteLater);
                    if (socket->bytesAvailable()) read();
                }
            });
            return server.listen(path);
        }
        ~Service() {
            server.close(); // Owned private fixture socket only.
        }
    };
    static QListWidgetItem *requestRow(OwnerApprovalPanel &panel,const QString &id,const QString &code) {
        auto item=new QListWidgetItem("Synthetic reviewed request",panel.rows);
        item->setData(Qt::UserRole,id);item->setData(Qt::UserRole+1,code);
        item->setData(Qt::UserRole+2,"ChatGPT");item->setData(Qt::UserRole+3,false);
        return item;
    }
    static QListWidgetItem *clientRow(OwnerApprovalPanel &panel,const QString &receipt) {
        auto item=new QListWidgetItem("Synthetic reviewed client",panel.clients);
        item->setData(Qt::UserRole,"Gemini");item->setData(Qt::UserRole+1,receipt);
        return item;
    }
    static OwnerApprovalPanel *panel() {
        auto p=new OwnerApprovalPanel;
        p->resize(560,340);
        p->configure(firstOrigin(),firstPort);
        p->show();
        if (!waitFor([p]{return p->windowHandle() && p->windowHandle()->isExposed();})) {
            delete p; return nullptr;
        }
        return p;
    }
    enum Scenario { SameApprove, SameRevoke, ProviderReplaced, SelectionAwayBack, ReceiptReplaced, Destroyed };
    static bool run(Scenario scenario,Service &first,Service &second) {
        auto p=panel();
        if (!check(p!=nullptr,"owner fixture window not actually exposed")) return false;
        QPointer<OwnerApprovalPanel> owner(p);
        const QString id(43,'a'), code(8,'b'), receipt(43,'c');
        p->rows->setCurrentItem(requestRow(*p,id,code));
        requestRow(*p,QString(43,'d'),QString(8,'e'));
        p->clients->setCurrentItem(clientRow(*p,receipt));
        const bool revoke=scenario==SameRevoke || scenario==ReceiptReplaced;
        const auto beforeFirst=first.requests.size(), beforeSecond=second.requests.size();
        bool exposed=false, answered=false, destroyed=false;
        QTimer poll, deadline;
        poll.setInterval(10);deadline.setSingleShot(true);
        QObject::connect(&poll,&QTimer::timeout,&poll,[&] {
            auto box=qobject_cast<QMessageBox*>(QApplication::activeModalWidget());
            if (!box || !box->windowHandle() || !box->windowHandle()->isExposed()) return;
            exposed=true;poll.stop();deadline.stop();
            QPointer<QMessageBox> liveDialog(box);
            if (scenario==ProviderReplaced) owner->configure(secondOrigin(),secondPort);
            else if (scenario==SelectionAwayBack) {
                owner->rows->setCurrentRow(1);owner->rows->setCurrentRow(0);
            } else if (scenario==ReceiptReplaced) {
                owner->clients->currentItem()->setData(Qt::UserRole+1,QString(43,'f'));
            } else if (scenario==Destroyed) {
                delete owner.data();destroyed=owner.isNull();
            }
            if (liveDialog) {answered=true;liveDialog->done(QMessageBox::Yes);}
        });
        QObject::connect(&deadline,&QTimer::timeout,&deadline,[&] {
            poll.stop();
            if (auto box=qobject_cast<QMessageBox*>(QApplication::activeModalWidget()))
                box->done(QMessageBox::Cancel);
        });
        poll.start();deadline.start(3000);
        if (revoke) p->revokeClient(); else p->decide(true);
        poll.stop();deadline.stop();
        const bool positive=scenario==SameApprove || scenario==SameRevoke;
        bool ok=check(exposed,"owner confirmation did not expose a genuine Wayland window");
        if (scenario==Destroyed) ok &= check(destroyed && owner.isNull(),"owner was not actually destroyed");
        else ok &= check(answered && owner,"confirmation did not receive synthetic Yes");
        if (positive) {
            ok &= check(waitFor([&]{return first.requests.size()==beforeFirst+1 && owner && !owner->busy;}),
                        "same review did not send and finish exact owned request");
            if (first.requests.size()==beforeFirst+1) {
                const auto actual=first.requests.back();
                const QJsonObject expected=revoke
                    ? QJsonObject{{"action","revoke_client"},{"client","Gemini"},{"receipt",receipt},{"origin",firstOrigin()}}
                    : QJsonObject{{"action","decide"},{"id",id},{"code",code},{"approve",true},{"origin",firstOrigin()}};
                ok &= check(actual==expected,"positive review sent different request");
            }
        } else {
            // Give any erroneously admitted socket event a bounded chance to
            // arrive; no stale action may contact either owned service.
            waitFor([]{return false;},100);
            ok &= check(first.requests.size()==beforeFirst && second.requests.size()==beforeSecond,
                        "stale review sent an owner decision");
            if (owner) ok &= check(owner->message->text()=="Owner request changed. Refresh and review again.",
                                   "stale review lost its guidance");
        }
        ok &= check(second.requests.size()==beforeSecond && first.valid && second.valid,"fake server scope/framing mismatch");
        const char *names[]={"same-approve","same-revoke","provider-replaced","selection-away-back","receipt-replaced","owner-destroyed"};
        std::printf("CONTROL_OWNER_REVIEW_CASE %s exposed=%d answered=%d sent=%d destroyed=%d\n",
                    names[scenario],exposed,answered,int(first.requests.size()-beforeFirst),destroyed);
        if (owner) delete owner.data();
        return ok;
    }
};
int main(int argc,char **argv) {
    QApplication app(argc,argv);
    using F=ControlOwnerReviewFixture;
    QFile marker(F::runtime()+"/control-owner-fixture-only");
    const QDir dir(F::runtime());
    struct stat status{};
    const auto name=QFile::encodeName(F::runtime());
    if (!F::check(QGuiApplication::platformName()=="wayland" &&
        qEnvironmentVariable("CONTROL_OWNER_PRIVATE_FIXTURE")=="1" &&
        !::lstat(name.constData(),&status) && S_ISDIR(status.st_mode) &&
        status.st_uid==::geteuid() && !(status.st_mode&0077) &&
        dir.entryList(QDir::AllEntries|QDir::Hidden|QDir::System|QDir::NoDotAndDotDot)==
            QStringList{"control-owner-fixture-only"} &&
        marker.open(QIODevice::ReadOnly) && marker.readAll()=="owned-private-control-owner-fixture\n",
        "refusing nonprivate owner fixture runtime")) return 2;
    F::Service first,second;
    if (!F::check(first.start(F::firstPort,F::firstOrigin()) && second.start(F::secondPort,F::secondOrigin()),
                  "owned synthetic local services unavailable")) return 1;
    for (const auto scenario:{F::SameApprove,F::SameRevoke,F::ProviderReplaced,F::SelectionAwayBack,F::ReceiptReplaced,F::Destroyed})
        if (!F::run(scenario,first,second)) return 1;
    if (!F::check(first.requests.size()==2 && second.requests.isEmpty(),"unexpected owner request count")) return 1;
    std::puts("CONTROL_OWNER_REVIEW_NATIVE_WAYLAND_PASS");
    return 0;
}
