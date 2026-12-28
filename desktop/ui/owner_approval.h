#ifdef Q_OS_LINUX
#include <QLocalSocket>
#include <QPointer>
#include "review_epoch.h"
#include <QSet>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

// The only native approval authority is the same Unix user as the service.
// The browser still consumes its independent original form/PKCE receipt.
class OwnerApprovalPanel : public QWidget {
    friend struct ControlOwnerReviewFixture;
    QLabel *message = new QLabel;
    QListWidget *rows = new QListWidget;
    QListWidget *clients = new QListWidget;
    QPushButton *disconnectClient = new QPushButton("Disconnect selected client");
    QPushButton *refresh = new QPushButton("Refresh requests");
    QPushButton *approve = new QPushButton("Approve");
    QPushButton *reject = new QPushButton("Reject / withdraw");
    QLocalSocket socket;
    QTimer deadline;
    DashboardReviewEpoch ownerReview;
    QString origin;
    quint16 port = 0;
    QByteArray input, request;
    bool decision = false;
    bool busy = false;

    void controls() {
        auto row = rows->currentItem();
        refresh->setEnabled(!busy && !origin.isEmpty() && port);
        approve->setEnabled(!busy && row && !row->data(Qt::UserRole+3).toBool());
        reject->setEnabled(!busy && row);
        disconnectClient->setEnabled(!busy && clients->currentItem());
    }
    void finish(const QString &text) {
        ownerReview.invalidate();
        deadline.stop();
        busy = false;
        request.clear();
        input.clear();
        socket.abort();
        message->setText(text);
        controls();
    }
    void failure(const QString &text) {
        rows->clear();
        clients->clear();
        finish(text);
    }
    bool privatePath(QString &path) const {
        const auto directory = QString("/run/user/%1").arg(::geteuid());
        struct stat parent{}, st{};
        auto name = QFile::encodeName(directory);
        if (::lstat(name.constData(), &parent) || !S_ISDIR(parent.st_mode)
            || parent.st_uid != ::geteuid() || (parent.st_mode & 0077)) return false;
        path = directory + QString("/control-owner-%1.sock").arg(port);
        name = QFile::encodeName(path);
        return !::lstat(name.constData(), &st) && S_ISSOCK(st.st_mode)
            && st.st_uid == ::geteuid() && !(st.st_mode & 0077);
    }
    void start(QJsonObject data, bool action) {
        if (busy || origin.isEmpty() || !port) return;
        ownerReview.invalidate();
        QString path;
        if (!privatePath(path)) {
            rows->clear();
            clients->clear();
            message->setText("Owner approval is unavailable. Start the named Cloudflare service and reload.");
            controls();
            return;
        }
        data.insert("origin",origin);
        decision = action;
        request = QJsonDocument(data).toJson(QJsonDocument::Compact) + "\n";
        input.clear();
        busy = true;
        deadline.start(3000);
        socket.connectToServer(path,QIODevice::ReadWrite);
        controls();
    }
    bool confirm(const QString &title,const QString &text) {
        // The actual Qt modal may outlive/destroy its parent during a nested
        // event loop. Heap ownership and QPointer avoid touching a retired
        // dialog or owner when exec() returns.
        auto box = new QMessageBox(QMessageBox::Question,title,text,
            QMessageBox::Yes|QMessageBox::Cancel,this);
        QPointer<QMessageBox> dialog(box);
        box->setDefaultButton(QMessageBox::Cancel);
        const auto answer = box->exec();
        if (dialog) delete dialog.data();
        return answer == QMessageBox::Yes;
    }
    void decide(bool allow) {
        auto row = rows->currentItem();
        if (busy || !row || (allow && row->data(Qt::UserRole+3).toBool())) return;
        const auto id = row->data(Qt::UserRole).toString();
        const auto code = row->data(Qt::UserRole+1).toString();
        const auto client = row->data(Qt::UserRole+2).toString();
        const auto approved = row->data(Qt::UserRole+3).toBool();
        const auto reviewedOrigin = origin;
        const auto reviewedPort = port;
        const auto review = ownerReview.capture();
        QPointer<OwnerApprovalPanel> owner(this);
        const auto text = allow
            ? "Authorize " + client + " to use Control's tools, including files, commands, browser and connected services? "
              "Check that the browser shows the same review code: " + code
            : "Reject or withdraw this exact pending request (" + code + ")?";
        if (!confirm("Control owner approval",text) || !owner) return;
        const auto selected = rows->currentItem();
        if (!ownerReview.admits(review, !busy && selected && origin == reviewedOrigin && port == reviewedPort &&
                selected->data(Qt::UserRole).toString() == id &&
                selected->data(Qt::UserRole+1).toString() == code &&
                selected->data(Qt::UserRole+2).toString() == client &&
                selected->data(Qt::UserRole+3).toBool() == approved && (!allow || !approved))) {
            message->setText("Owner request changed. Refresh and review again."); return;
        }
        start({{"action","decide"},{"id",id},{"code",code},{"approve",allow}},true);
    }
    void revokeClient() {
        auto selected=clients->currentItem();
        if (busy || !selected) return;
        const auto client=selected->data(Qt::UserRole).toString();
        const auto receipt=selected->data(Qt::UserRole+1).toString();
        const auto reviewedOrigin=origin;
        const auto reviewedPort=port;
        const auto review=ownerReview.capture();
        QPointer<OwnerApprovalPanel> owner(this);
        if (!confirm("Disconnect Control client",
            "Revoke the reviewed active and pending authorizations for "+client+"? "
            "Future tool requests and refreshes will be denied; already admitted operations may finish. "
            "The provider account and tunnel are not deleted.") || !owner) return;
        const auto current=clients->currentItem();
        if (!ownerReview.admits(review, !busy && current && origin == reviewedOrigin && port == reviewedPort &&
                current->data(Qt::UserRole).toString() == client &&
                current->data(Qt::UserRole+1).toString() == receipt)) {
            message->setText("Owner request changed. Refresh and review again."); return;
        }
        start({{"action","revoke_client"},{"client",client},{"receipt",receipt}},true);
    }
    static bool identifier(const QString &text,int size) {
        if (text.size()!=size) return false;
        for (const auto c:text) {
            const auto n=c.unicode();
            if (!((n>='a'&&n<='z')||(n>='A'&&n<='Z')||(n>='0'&&n<='9')||n=='_'||n=='-')) return false;
        }
        return true;
    }
    void result(const QByteArray &bytes) {
        QJsonParseError error;
        const auto doc=QJsonDocument::fromJson(bytes,&error);
        if (!doc.isObject()||error.error!=QJsonParseError::NoError)
            return failure("Invalid owner approval response.");
        const auto value=doc.object();
        if (value["origin"].toString()!=origin||!value["ok"].isBool()||!value["reviews"].isArray()||!value["clients"].isArray())
            return failure("The running service does not match this connection.");
        const auto reviews=value["reviews"].toArray();
        if (reviews.size()>1024) return failure("Owner review response exceeded the supported size.");
        rows->clear();
        for (const auto &entry:reviews) {
            const auto review=entry.toObject();
            const auto id=review["id"].toString(),code=review["code"].toString(),client=review["client"].toString();
            if (!identifier(id,43)||!identifier(code,8)||(client!="ChatGPT"&&client!="Gemini")
                ||review["origin"].toString()!=origin||!review["approved"].isBool()
                ||review["remaining_seconds"].toInt(-1)<0||review["remaining_seconds"].toInt()>1800) {
                rows->clear();return failure("Invalid owner review.");
            }
            const bool approved=review["approved"].toBool();
            auto item=new QListWidgetItem(client+" — "+code+(approved?" — approved, return to browser":" — awaiting approval"),rows);
            item->setData(Qt::UserRole,id);
            item->setData(Qt::UserRole+1,code);
            item->setData(Qt::UserRole+2,client);
            item->setData(Qt::UserRole+3,approved);
        }
        const auto connected=value["clients"].toArray();
        if(connected.size()>2)return failure("Invalid connected-client inventory.");
        clients->clear();
        QSet<QString> seen;
        for(const auto &entry:connected){
            const auto row=entry.toObject();
            const auto client=row["client"].toString(),receipt=row["receipt"].toString();
            const auto access=row["access_count"].toInt(-1),renew=row["refresh_count"].toInt(-1);
            const auto pending=row["pending_count"].toInt(-1),codes=row["code_count"].toInt(-1);
            if((client!="ChatGPT"&&client!="Gemini")||seen.contains(client)||!identifier(receipt,43)
                ||access<0||renew<0||pending<0||codes<0||access>1024||renew>1024||pending>1024||codes>1024)
                return failure("Invalid connected-client inventory.");
            seen.insert(client);
            auto item=new QListWidgetItem(client+QString(" — %1 active, %2 renewable, %3 pending").arg(access).arg(renew).arg(pending+codes),clients);
            item->setData(Qt::UserRole,client);item->setData(Qt::UserRole+1,receipt);
        }
        finish(!value["ok"].toBool()?"Decision could not be confirmed; review the refreshed list."
            : decision?"Owner decision recorded. Continue in the original browser if you approved a pending request."
            : reviews.isEmpty()?"No pending owner requests. Refresh after starting the connector sign-in."
            :"Compare the browser's code before approving a request.");
    }
public:
    explicit OwnerApprovalPanel(QWidget *parent=nullptr):QWidget(parent){
        auto box=new QVBoxLayout(this);
        box->setContentsMargins(0,0,0,0);
        auto title=new QLabel("Owner approval");
        auto titleFont=title->font();
        titleFont.setWeight(QFont::DemiBold);
        title->setFont(titleFont);
        box->addWidget(title);
        message->setTextFormat(Qt::PlainText);
        message->setWordWrap(true);
        box->addWidget(message);
        smallthingz::useSlimBars(*rows, QStringLiteral("controlOwnerRequestsScroll"));
        rows->setMinimumHeight(90);
        box->addWidget(rows);
        auto actions=new QHBoxLayout;
        for(auto button:{refresh,approve,reject})actions->addWidget(button);
        actions->addStretch();
        box->addLayout(actions);
        auto connectedTitle=new QLabel("Connected clients");
        box->addWidget(connectedTitle);
        smallthingz::useSlimBars(*clients, QStringLiteral("controlOwnerClientsScroll"));
        clients->setMinimumHeight(65);
        box->addWidget(clients);
        box->addWidget(disconnectClient);
        connect(disconnectClient,&QPushButton::clicked,this,&OwnerApprovalPanel::revokeClient);
        connect(clients,&QListWidget::itemSelectionChanged,this,[this]{ownerReview.invalidate();controls();});
        deadline.setSingleShot(true);
        connect(&deadline,&QTimer::timeout,this,[this]{failure("Owner approval response timed out; refresh before repeating a decision.");});
        connect(refresh,&QPushButton::clicked,this,[this]{start({{"action","list"}},false);});
        connect(approve,&QPushButton::clicked,this,[this]{decide(true);});
        connect(reject,&QPushButton::clicked,this,[this]{decide(false);});
        connect(rows,&QListWidget::itemSelectionChanged,this,[this]{ownerReview.invalidate();controls();});
        connect(&socket,&QLocalSocket::connected,this,[this]{
            struct ucred peer{};
            socklen_t length=sizeof(peer);
            const auto fd=socket.socketDescriptor();
            if(fd<0||::getsockopt(int(fd),SOL_SOCKET,SO_PEERCRED,&peer,&length)
                ||length!=sizeof(peer)||peer.uid!=::geteuid()) return failure("Untrusted owner approval peer.");
            if(socket.write(request)!=request.size()) return failure("Could not send owner approval request.");
        });
        connect(&socket,&QLocalSocket::readyRead,this,[this]{
            input+=socket.readAll();
            if(input.size()>1024*1024+1)return failure("Owner approval response too large.");
            const auto end=input.indexOf('\n');
            if(end>=0) {
                if(end!=input.size()-1)return failure("Invalid owner approval response framing.");
                result(input.left(end));
            }
        });
        connect(&socket,&QLocalSocket::errorOccurred,this,[this](QLocalSocket::LocalSocketError e){
            if(busy&&e!=QLocalSocket::PeerClosedError)failure("Owner approval service is unavailable.");
        });
        connect(&socket,&QLocalSocket::disconnected,this,[this]{
            if(busy)failure("Owner approval connection ended; refresh before repeating a decision.");
        });
        controls();
    }
    void configure(const QString &expected,quint16 servicePort){
        if(origin==expected&&port==servicePort)return;
        origin=expected; port=servicePort;
        finish("Refresh to see requests from the running named connection.");
        rows->clear();
        clients->clear();
        setVisible(!origin.isEmpty()&&port);
        controls();
    }
};
#endif
