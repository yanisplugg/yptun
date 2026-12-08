package workspace

import "net/url"

// Public Workspace web client identifiers and protocol capability descriptors.
// Fresh invitation-scoped grants are requested at runtime.

const callsClientID = "CIAPPDKGDIHBABABA"

func workspaceClientFields() url.Values {
	return url.Values{
		"k":                     {"ic1zmlWFTdkiTnkL"},
		"view":                  {"online"},
		"clientName":            {"webVKTeams"},
		"language":              {"en-US"},
		"sessionTimeout":        {"2592000"},
		"assertCaps":            {"094613584C7F11D18222444553540000,0946135C4C7F11D18222444553540000,0946135b4c7f11d18222444553540000,0946135E4C7F11D18222444553540000,AABC2A1AF270424598B36993C6231952,1f99494e76cbc880215d6aeab8e42268,A20C362CD4944B6EA3D1E77642201FD8,B5ED3E51C7AC4137B5926BC686E7A60D,094613504c7f11d18222444553540000,094613514c7f11d18222444553540000,094613564c7f11d18222444553540000,094613503c7f11d18222444553540000"},
		"interestCaps":          {"8eec67ce70d041009409a7c1602a5c84,094613504c7f11d18222444553540000,094613514c7f11d18222444553540000,094613564c7f11d18222444553540000"},
		"subscriptions":         {"[{\"type\":\"status\"}]"},
		"events":                {"myInfo,presence,buddylist,typing,hiddenChat,hist,mchat,sentIM,imState,dataIM,offlineIM,userAddedToBuddyList,service,lifestream,apps,permitDeny,diff,webrtcMsg"},
		"includePresenceFields": {"aimId,displayId,friendly,friendlyName,state,userType,statusMsg,statusTime,ssl,mute,counterEnabled,abContactName,abPhoneNumber,abPhones,official,quiet,autoAddition,largeIconId,nick,userState"},
	}
}
